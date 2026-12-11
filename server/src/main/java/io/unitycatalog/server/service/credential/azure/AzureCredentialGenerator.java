package io.unitycatalog.server.service.credential.azure;

import com.azure.core.credential.TokenCredential;
import com.azure.core.exception.ClientAuthenticationException;
import com.azure.core.exception.HttpResponseException;
import com.azure.core.http.HttpClient;
import com.azure.core.util.Context;
import com.azure.identity.ClientSecretCredentialBuilder;
import com.azure.storage.blob.models.BlobStorageException;
import com.azure.storage.common.sas.SasProtocol;
import com.azure.storage.file.datalake.DataLakeDirectoryClient;
import com.azure.storage.file.datalake.DataLakeServiceClient;
import com.azure.storage.file.datalake.DataLakeServiceClientBuilder;
import com.azure.storage.file.datalake.models.DataLakeStorageException;
import com.azure.storage.file.datalake.models.UserDelegationKey;
import com.azure.storage.file.datalake.sas.DataLakeServiceSasSignatureValues;
import com.azure.storage.file.datalake.sas.PathSasPermission;
import com.github.benmanes.caffeine.cache.AsyncCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.microsoft.aad.msal4j.AuthenticationErrorCode;
import com.microsoft.aad.msal4j.MsalClientException;
import com.microsoft.aad.msal4j.MsalServiceException;
import com.microsoft.aad.msal4j.MsalThrottlingException;
import io.netty.channel.ChannelException;
import io.unitycatalog.server.exception.BaseException;
import io.unitycatalog.server.exception.ErrorCode;
import io.unitycatalog.server.service.credential.CredentialContext;
import io.unitycatalog.server.utils.NormalizedURL;
import io.unitycatalog.server.utils.ValidationUtils;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.Exceptions;

/** Generates temporary Azure storage credentials for a {@link CredentialContext}. */
public interface AzureCredentialGenerator {
  AzureCredential generate(CredentialContext ctx);

  /** Test-only generator returning a static placeholder token from {@link ADLSStorageConfig}. */
  class StaticAzureCredentialGenerator implements AzureCredentialGenerator {
    private final ADLSStorageConfig config;

    public StaticAzureCredentialGenerator(ADLSStorageConfig config) {
      this.config = config;
    }

    @Override
    public AzureCredential generate(CredentialContext ctx) {
      String sasToken =
          String.format(
              "%s/%s/%s", config.getTenantId(), config.getClientId(), config.getClientSecret());
      return AzureCredential.builder()
          .sasToken(sasToken)
          .expirationTimeInEpochMillis(253370790000000L)
          .build();
    }
  }

  /**
   * Generates directory-scoped Azure Data Lake Storage Gen2 User Delegation SAS tokens for a single
   * storage account host.
   *
   * <p>Each SAS is signed for {@code [now - 10m, min(now + 50m, key.signedExpiry)]} (at most a
   * 60-minute signed interval), which complies with Azure storage accounts configured with a 1-hour
   * SAS expiration policy in block mode while providing up to 50 minutes of usable lifetime from
   * issuance.
   *
   * <p>Caches the account's {@link UserDelegationKey} for a 2-hour validity window ({@code [now -
   * 10m, now + 110m]}) via a Caffeine {@link AsyncCache} so concurrent cache misses share one Azure
   * request and failed fetches are evicted immediately for retry. This cache exists alongside
   * {@link io.unitycatalog.server.service.credential.CachingCloudCredentialVendor} because the
   * outer cache is keyed per path/table and privilege set, whereas a single User Delegation Key
   * signs SAS tokens for all paths and tables in the same storage account; this trades an extra
   * round-trip per table for up to the SAS lifetime (~50 minutes) of revocation delay if the
   * signing identity's permissions are revoked while the key remains cached. Cached keys are
   * refreshed once within 60 minutes of expiry (50-minute usable SAS lifetime + 10-minute safety
   * margin) so every SAS signed with a cached key expires at least 10 minutes before the key
   * itself.
   */
  class DatalakeCredentialGenerator implements AzureCredentialGenerator {
    private static final Logger LOGGER = LoggerFactory.getLogger(DatalakeCredentialGenerator.class);

    /** Backdate start times to tolerate clock skew between Unity Catalog and Azure Storage. */
    static final Duration CLOCK_SKEW_BACKDATE = Duration.ofMinutes(10);

    /**
     * Total signed interval ({@code se - st}) of each vended User Delegation SAS. With {@link
     * #CLOCK_SKEW_BACKDATE} of 10 minutes, the signed window is {@code [now - 10m, now + 50m]},
     * keeping the signed interval at 60 minutes so accounts with a 1-hour SAS expiration policy in
     * block mode accept the token.
     */
    static final Duration SAS_DURATION = Duration.ofHours(1);

    /**
     * Future lifetime requested for a User Delegation Key from {@code now}. Combined with {@link
     * #CLOCK_SKEW_BACKDATE}, the total requested UDK window is 2 hours ({@code [now - 10m, now +
     * 110m]}).
     */
    static final Duration UDK_LIFETIME_FROM_NOW = Duration.ofMinutes(110);

    /**
     * A cached UDK is served only while at least this much time remains before its expiry
     * (50-minute usable SAS lifetime from {@code now} + 10-minute safety margin = 60 minutes),
     * ensuring every SAS signed with a cached key expires at least 10 minutes before the key
     * itself.
     */
    static final Duration UDK_REFRESH_MARGIN = SAS_DURATION;

    private static final int MAX_CAUSE_CHAIN_DEPTH = 16;

    // Matches the HTTP status code embedded by MSAL's MsalServiceExceptionFactory when an Entra
    // error response has an empty or non-JSON body and MsalServiceException.statusCode() is null.
    private static final Pattern MSAL_STATUS_CODE_PATTERN =
        Pattern.compile("status code:?\\s*(\\d{3})");

    private final ADLSStorageConfig config;
    private final String accountHost;
    private final HttpClient httpClient;
    private final Clock clock;
    private final Supplier<ClientSecretCredentialBuilder> credentialBuilderSupplier;
    private final BiFunction<String, TokenCredential, DataLakeServiceClient> serviceClientFactory;

    private volatile DataLakeServiceClient serviceClient;
    private final AsyncCache<String, CachedUdk> udkCache;

    /**
     * Creates a generator for {@code accountHost} sharing {@code httpClient} and using {@code
     * clock} for timestamps and UDK cache expiry.
     */
    DatalakeCredentialGenerator(
        ADLSStorageConfig config, String accountHost, HttpClient httpClient, Clock clock) {
      this(
          config,
          accountHost,
          httpClient,
          clock,
          ClientSecretCredentialBuilder::new,
          (account, cred) ->
              new DataLakeServiceClientBuilder()
                  .httpClient(httpClient)
                  .endpoint("https://" + account)
                  .credential(cred)
                  .buildClient());
    }

    /** Test constructor allowing deterministic injection of clients, credentials, and clock. */
    DatalakeCredentialGenerator(
        ADLSStorageConfig config,
        String accountHost,
        HttpClient httpClient,
        Clock clock,
        Supplier<ClientSecretCredentialBuilder> credentialBuilderSupplier,
        BiFunction<String, TokenCredential, DataLakeServiceClient> serviceClientFactory) {
      this.config = Objects.requireNonNull(config, "config");
      this.accountHost = Objects.requireNonNull(accountHost, "accountHost");
      this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
      this.clock = Objects.requireNonNull(clock, "clock");
      this.credentialBuilderSupplier =
          Objects.requireNonNull(credentialBuilderSupplier, "credentialBuilderSupplier");
      this.serviceClientFactory =
          Objects.requireNonNull(serviceClientFactory, "serviceClientFactory");
      this.udkCache =
          Caffeine.newBuilder()
              .maximumSize(1)
              .ticker(() -> TimeUnit.MILLISECONDS.toNanos(clock.millis()))
              .expireAfter(new UntilServeDeadline())
              // Run UDK fetches and Caffeine's small eviction work on the calling thread rather
              // than the ForkJoinPool common pool.
              .executor(Runnable::run)
              .buildAsync();
    }

    @Override
    public AzureCredential generate(CredentialContext ctx) {
      ValidationUtils.checkNotNull(ctx, "CredentialContext must not be null.");
      List<NormalizedURL> locations = ctx.getLocations();
      ValidationUtils.checkArgument(
          locations != null && locations.size() == 1,
          "Azure credential vending supports exactly one location, got %d.",
          locations == null ? 0 : locations.size());

      ADLSLocationUtils.ADLSLocationParts locationParts =
          ADLSLocationUtils.parseDatalakeLocation(locations.get(0));
      ValidationUtils.checkArgument(
          accountHost.equals(locationParts.canonicalAccount()),
          "Generator for account '%s' cannot sign location for account '%s'.",
          accountHost,
          locationParts.canonicalAccount());
      PathSasPermission perms = resolvePrivileges(ctx.getPrivileges());

      DataLakeServiceClient client = getOrCreateServiceClient();
      UserDelegationKey key = getOrFetchUserDelegationKey(client);

      OffsetDateTime now = clock.instant().atOffset(ZoneOffset.UTC);
      validateKeyNotExpired(key, accountHost, now);

      OffsetDateTime sasStart = now.minus(CLOCK_SKEW_BACKDATE);
      OffsetDateTime sasExpiry = sasStart.plus(SAS_DURATION);
      if (key.getSignedExpiry() != null
          && key.getSignedExpiry().toInstant().isBefore(sasExpiry.toInstant())) {
        sasExpiry = key.getSignedExpiry().withOffsetSameInstant(ZoneOffset.UTC);
      }

      DataLakeServiceSasSignatureValues sasSignatureValues =
          new DataLakeServiceSasSignatureValues(sasExpiry, perms).setStartTime(sasStart);
      if ("abfss".equals(locationParts.scheme())) {
        sasSignatureValues.setProtocol(SasProtocol.HTTPS_ONLY);
      }

      // Strip leading and trailing slashes so directory depth (sdd) matches the canonical path;
      // Hadoop ABFS also strips trailing slashes on some operations.
      String rawPath = locationParts.path();
      String path = rawPath == null ? "" : rawPath.replaceAll("^/+|/+$", "");

      DataLakeDirectoryClient directoryClient =
          client.getFileSystemClient(locationParts.container()).getDirectoryClient(path);
      // Pass the canonical account name explicitly: the 2-arg overload infers the account name
      // from the endpoint URL and throws NPE when the account name contains "blob".
      String sasToken =
          directoryClient.generateUserDelegationSas(
              sasSignatureValues, key, locationParts.canonicalAccountName(), Context.NONE);

      return AzureCredential.builder()
          .sasToken(sasToken)
          .expirationTimeInEpochMillis(sasExpiry.toInstant().toEpochMilli())
          .build();
    }

    private DataLakeServiceClient getOrCreateServiceClient() {
      DataLakeServiceClient client = serviceClient;
      if (client == null) {
        synchronized (this) {
          client = serviceClient;
          if (client == null) {
            client = serviceClientFactory.apply(accountHost, createTokenCredential());
            serviceClient = client;
          }
        }
      }
      return client;
    }

    private TokenCredential createTokenCredential() {
      if (config.getTenantId() == null
          || config.getTenantId().isBlank()
          || config.getClientId() == null
          || config.getClientId().isBlank()
          || config.getClientSecret() == null
          || config.getClientSecret().isBlank()) {
        LOGGER.warn(
            "Missing or blank Azure Entra credential configuration for account '{}'."
                + " Verify the configured tenantId, clientId, and clientSecret.",
            accountHost);
        throw new BaseException(
            ErrorCode.FAILED_PRECONDITION,
            "Invalid Azure Entra credential configuration for the storage account."
                + " Verify the configured tenantId, clientId, and clientSecret.");
      }
      try {
        return credentialBuilderSupplier
            .get()
            .tenantId(config.getTenantId())
            .clientId(config.getClientId())
            .clientSecret(config.getClientSecret())
            .httpClient(httpClient)
            .build();
      } catch (RuntimeException e) {
        LOGGER.warn(
            "Failed to initialize Azure Entra credentials for account '{}' ({})."
                + " Verify the configured tenantId, clientId, and clientSecret.",
            accountHost,
            e.getClass().getSimpleName());
        throw new BaseException(
            ErrorCode.FAILED_PRECONDITION,
            "Invalid Azure Entra credential configuration for the storage account."
                + " Verify the configured tenantId, clientId, and clientSecret.");
      }
    }

    private UserDelegationKey getOrFetchUserDelegationKey(DataLakeServiceClient client) {
      // Insert an incomplete CompletableFuture inside Caffeine's compute callback and run the
      // blocking Azure fetch outside it on the calling thread. This avoids holding Caffeine's map
      // lock during network I/O, keeps concurrent misses sharing one in-flight future on both
      // success and failure, and lets Caffeine automatically evict failed futures for retry.
      AtomicReference<CompletableFuture<CachedUdk>> created = new AtomicReference<>();
      CompletableFuture<CachedUdk> future =
          udkCache.get(
              accountHost,
              (ignoredKey, ignoredExecutor) -> {
                CompletableFuture<CachedUdk> inFlight = new CompletableFuture<>();
                created.set(inFlight);
                return inFlight;
              });
      CompletableFuture<CachedUdk> ownFuture = created.get();
      if (ownFuture != null) {
        try {
          CachedUdk fetched = fetchUserDelegationKey(client);
          ownFuture.complete(fetched);
          return fetched.key();
        } catch (Throwable t) {
          ownFuture.completeExceptionally(t);
          throw t;
        }
      }
      return awaitUdkFuture(future, accountHost).key();
    }

    /** Visible for testing: returns the cached or currently in-flight UDK future. */
    CompletableFuture<?> cachedOrInFlightUdkFuture() {
      return udkCache.asMap().get(accountHost);
    }

    private static CachedUdk awaitUdkFuture(
        CompletableFuture<CachedUdk> future, String accountHost) {
      try {
        if (future.isDone()) {
          return future.join();
        }
        return future.get();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new BaseException(
            ErrorCode.UNAVAILABLE, "Interrupted while waiting for Azure user delegation key.", e);
      } catch (CompletionException | ExecutionException e) {
        Throwable cause = e.getCause();
        if (cause instanceof BaseException baseException) {
          throw baseException;
        }
        if (cause instanceof Error error) {
          throw error;
        }
        throw mapAzureException(cause != null ? cause : e, accountHost);
      }
    }

    private CachedUdk fetchUserDelegationKey(DataLakeServiceClient client) {
      OffsetDateTime now = clock.instant().atOffset(ZoneOffset.UTC);
      long nowEpochMs = now.toInstant().toEpochMilli();
      OffsetDateTime udkStart = now.minus(CLOCK_SKEW_BACKDATE);
      OffsetDateTime udkExpiry = now.plus(UDK_LIFETIME_FROM_NOW);
      long fetchStartNanos = System.nanoTime();
      UserDelegationKey key;
      try {
        key = client.getUserDelegationKey(udkStart, udkExpiry);
      } catch (Exception e) {
        throw mapAzureException(e, accountHost);
      }
      long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - fetchStartNanos);
      LOGGER.debug(
          "Fetched Azure user delegation key for account '{}' in {} ms.", accountHost, elapsedMs);

      if (key == null) {
        LOGGER.warn(
            "Azure Storage returned a null user delegation key for account '{}'.", accountHost);
        throw new BaseException(
            ErrorCode.INTERNAL, "Azure Storage returned an empty user delegation key.");
      }

      validateKeyNotExpired(key, accountHost, now);

      Instant effectiveExpiry = udkExpiry.toInstant();
      if (key.getSignedExpiry() != null
          && key.getSignedExpiry().toInstant().isBefore(effectiveExpiry)) {
        effectiveExpiry = key.getSignedExpiry().toInstant();
      }
      long serveUntilEpochMs = effectiveExpiry.minus(UDK_REFRESH_MARGIN).toEpochMilli();
      if (serveUntilEpochMs <= nowEpochMs) {
        LOGGER.warn(
            "Fetched Azure user delegation key for account '{}' expires too soon ({}) to cache.",
            accountHost,
            effectiveExpiry);
        // Set serveUntil to nowEpochMs so UntilServeDeadline immediately expires the entry
        // (TTL = 0) while still returning the freshly fetched key to this caller.
        return new CachedUdk(key, nowEpochMs);
      }
      return new CachedUdk(key, serveUntilEpochMs);
    }

    private static void validateKeyNotExpired(
        UserDelegationKey key, String accountHost, OffsetDateTime now) {
      if (key.getSignedExpiry() == null) {
        return;
      }
      Instant keyExpiry = key.getSignedExpiry().toInstant();
      if (!keyExpiry.isAfter(now.toInstant())
          || (key.getSignedStart() != null
              && !keyExpiry.isAfter(key.getSignedStart().toInstant()))) {
        LOGGER.warn(
            "Azure Storage returned an expired user delegation key for account '{}'"
                + " (signedStart={}, signedExpiry={}, now={}).",
            accountHost,
            key.getSignedStart(),
            key.getSignedExpiry(),
            now);
        throw new BaseException(
            ErrorCode.INTERNAL, "Azure Storage returned an expired user delegation key.");
      }
    }

    /**
     * Maps Unity Catalog privileges to least-privilege Azure ADLS Gen2 {@link PathSasPermission}s.
     *
     * <ul>
     *   <li>{@code SELECT} (read-only): Read ({@code r}) and List ({@code l}) &rarr; {@code rl}.
     *       Read already covers {@code getFileStatus} and path metadata queries.
     *   <li>{@code UPDATE} (read-write): Read ({@code r}), Create ({@code c}), Write ({@code w}),
     *       Delete ({@code d}), List ({@code l}), and Move ({@code m}) &rarr; {@code rcwdlm}.
     * </ul>
     *
     * <p>The following permissions are intentionally omitted:
     *
     * <ul>
     *   <li>Execute ({@code e}): on Hierarchical Namespace accounts, Execute permits changing POSIX
     *       ACLs, permissions, and owning groups when the signing principal owns the path.
     *   <li>Add ({@code a}): applies only to Blob Storage append blobs; ADLS Gen2 DFS append and
     *       flush operations use Write ({@code w}).
     *   <li>Manage Ownership ({@code o}) and Manage Access Control ({@code p}): ACL and ownership
     *       mutations are out of scope for table and volume data access.
     * </ul>
     */
    static PathSasPermission resolvePrivileges(Set<CredentialContext.Privilege> privileges) {
      ValidationUtils.checkArgument(
          privileges != null && !privileges.isEmpty(),
          "Azure credential vending requires at least one privilege.");
      PathSasPermission result = new PathSasPermission();
      if (privileges.contains(CredentialContext.Privilege.UPDATE)) {
        result
            .setReadPermission(true)
            .setCreatePermission(true)
            .setWritePermission(true)
            .setDeletePermission(true)
            .setListPermission(true)
            .setMovePermission(true);
      } else if (privileges.contains(CredentialContext.Privilege.SELECT)) {
        result.setReadPermission(true).setListPermission(true);
      } else {
        throw new BaseException(
            ErrorCode.INVALID_ARGUMENT, "Unsupported privileges for Azure credential vending.");
      }
      return result;
    }

    /**
     * Maps Azure SDK, Entra/MSAL authentication, storage, and transport failures to actionable
     * {@link BaseException}s without exposing secrets or sensitive credential fields to callers.
     */
    static BaseException mapAzureException(Throwable failure, String accountHost) {
      if (failure instanceof BaseException baseException) {
        return baseException;
      }

      Throwable unwrapped = unwrapException(failure);
      if (unwrapped instanceof BaseException baseException) {
        return baseException;
      }

      // Detect InterruptedException before SDK/network mappings so interrupting an SDK retry sleep
      // restores the thread's interrupt flag and returns UNAVAILABLE instead of INTERNAL.
      InterruptedException interruptedException =
          findInCauseChain(unwrapped, InterruptedException.class);
      if (interruptedException != null) {
        Thread.currentThread().interrupt();
        LOGGER.warn(
            "Interrupted while fetching Azure user delegation key for account '{}'.",
            accountHost,
            failure);
        return new BaseException(
            ErrorCode.UNAVAILABLE,
            "Interrupted while fetching Azure user delegation key.",
            unwrapped);
      }

      // Inspect MSAL exceptions before ClientAuthenticationException so transient Entra throttling
      // or 5xx outages wrapped by azure-identity still map to UNAVAILABLE instead of
      // FAILED_PRECONDITION.
      MsalServiceException msalServiceException =
          findInCauseChain(unwrapped, MsalServiceException.class);
      if (msalServiceException != null) {
        return mapMsalServiceException(msalServiceException, accountHost, unwrapped, failure);
      }

      MsalClientException msalClientException =
          findInCauseChain(unwrapped, MsalClientException.class);
      if (msalClientException != null) {
        return mapMsalClientException(msalClientException, accountHost, unwrapped, failure);
      }

      ClientAuthenticationException authException =
          findInCauseChain(unwrapped, ClientAuthenticationException.class);
      if (authException != null) {
        LOGGER.warn(
            "Azure Entra authentication failed while vending credentials for account '{}': {}",
            accountHost,
            authException.getMessage(),
            failure);
        return new BaseException(
            ErrorCode.FAILED_PRECONDITION,
            "Azure authentication failed for the storage account. Verify the configured Azure"
                + " Entra credentials (tenant ID, client ID, and client secret).",
            unwrapped);
      }

      DataLakeStorageException dlException =
          findInCauseChain(unwrapped, DataLakeStorageException.class);
      if (dlException != null) {
        return mapStorageHttpError(
            dlException.getStatusCode(),
            dlException.getErrorCode(),
            accountHost,
            unwrapped,
            failure);
      }

      BlobStorageException blobException = findInCauseChain(unwrapped, BlobStorageException.class);
      if (blobException != null) {
        String errorCode =
            blobException.getErrorCode() == null ? null : blobException.getErrorCode().toString();
        return mapStorageHttpError(
            blobException.getStatusCode(), errorCode, accountHost, unwrapped, failure);
      }

      HttpResponseException httpException =
          findInCauseChain(unwrapped, HttpResponseException.class);
      if (httpException != null && httpException.getResponse() != null) {
        return mapStorageHttpError(
            httpException.getResponse().getStatusCode(), null, accountHost, unwrapped, failure);
      }

      if (isTransientNetworkFailure(unwrapped)) {
        LOGGER.warn(
            "Transient network or timeout error while vending Azure credentials for account"
                + " '{}': {}",
            accountHost,
            unwrapped.getMessage(),
            failure);
        return new BaseException(
            ErrorCode.UNAVAILABLE,
            "Failed to reach Azure while issuing temporary storage credentials. Try again.",
            unwrapped);
      }

      LOGGER.warn(
          "Unexpected error while vending Azure credentials for account '{}': {}",
          accountHost,
          unwrapped.getMessage(),
          failure);
      return new BaseException(
          ErrorCode.INTERNAL, "Failed to vend temporary Azure storage credentials.", unwrapped);
    }

    private static BaseException mapMsalServiceException(
        MsalServiceException msalException,
        String accountHost,
        Throwable unwrapped,
        Throwable original) {
      Integer statusCode = extractMsalStatusCode(msalException);
      String errorCode = msalException.errorCode();
      LOGGER.warn(
          "Azure Entra authentication service error (status={}, errorCode={}) while vending"
              + " credentials for account '{}'.",
          statusCode,
          errorCode,
          accountHost,
          original);
      if (msalException instanceof MsalThrottlingException
          || AuthenticationErrorCode.THROTTLED_REQUEST.equalsIgnoreCase(errorCode)
          || AuthenticationErrorCode.HTTP_TIMEOUT.equalsIgnoreCase(errorCode)
          || AuthenticationErrorCode.INVALID_JSON.equalsIgnoreCase(errorCode)
          || "temporarily_unavailable".equalsIgnoreCase(errorCode)
          || "server_error".equalsIgnoreCase(errorCode)
          || (statusCode != null && (statusCode == 408 || statusCode == 429 || statusCode >= 500))
          || isTransientNetworkFailure(msalException)) {
        return new BaseException(
            ErrorCode.UNAVAILABLE,
            "Azure Entra authentication is temporarily unavailable while issuing temporary"
                + " storage credentials. Try again.",
            unwrapped);
      }
      return new BaseException(
          ErrorCode.FAILED_PRECONDITION,
          "Azure authentication failed for the storage account. Verify the configured Azure Entra"
              + " credentials (tenant ID, client ID, and client secret).",
          unwrapped);
    }

    private static BaseException mapMsalClientException(
        MsalClientException msalException,
        String accountHost,
        Throwable unwrapped,
        Throwable original) {
      String errorCode = msalException.errorCode();
      LOGGER.warn(
          "Azure Entra client error (errorCode={}) while vending credentials for account '{}'.",
          errorCode,
          accountHost,
          original);
      if (isTransientNetworkFailure(msalException)
          || AuthenticationErrorCode.HTTP_TIMEOUT.equalsIgnoreCase(errorCode)
          || AuthenticationErrorCode.THROTTLED_REQUEST.equalsIgnoreCase(errorCode)
          || AuthenticationErrorCode.INVALID_JSON.equalsIgnoreCase(errorCode)) {
        return new BaseException(
            ErrorCode.UNAVAILABLE,
            "Failed to reach Azure Entra while issuing temporary storage credentials. Try again.",
            unwrapped);
      }
      return new BaseException(
          ErrorCode.FAILED_PRECONDITION,
          "Azure authentication failed for the storage account. Verify the configured Azure Entra"
              + " credentials (tenant ID, client ID, and client secret).",
          unwrapped);
    }

    private static Integer extractMsalStatusCode(MsalServiceException msalException) {
      if (msalException.statusCode() != null) {
        return msalException.statusCode();
      }
      String message = msalException.getMessage();
      if (message != null) {
        Matcher matcher = MSAL_STATUS_CODE_PATTERN.matcher(message);
        if (matcher.find()) {
          return Integer.parseInt(matcher.group(1));
        }
      }
      return null;
    }

    private static BaseException mapStorageHttpError(
        int statusCode,
        String azureErrorCode,
        String accountHost,
        Throwable unwrapped,
        Throwable original) {
      LOGGER.warn(
          "Azure Storage returned HTTP {} (errorCode={}) while fetching user delegation key for"
              + " account '{}'.",
          statusCode,
          azureErrorCode,
          accountHost,
          original);
      // Match recognized Azure storage error codes before generic status-code fallbacks so e.g.
      // HTTP 403 AccountIsDisabled reports a disabled account instead of a missing RBAC role.
      if ("AccountIsDisabled".equals(azureErrorCode)) {
        return new BaseException(
            ErrorCode.FAILED_PRECONDITION,
            "Azure storage account is disabled and cannot issue user delegation SAS tokens.",
            unwrapped);
      }
      if ("HierarchicalNamespaceNotEnabled".equals(azureErrorCode)
          || "FeatureNotSupportedForAccount".equals(azureErrorCode)) {
        return new BaseException(
            ErrorCode.FAILED_PRECONDITION,
            "Azure storage account does not support user delegation SAS tokens"
                + " (verify that hierarchical namespace / ADLS Gen2 is enabled).",
            unwrapped);
      }
      if ("AccountRequiresHttps".equals(azureErrorCode)) {
        return new BaseException(
            ErrorCode.FAILED_PRECONDITION,
            "Azure storage account requires HTTPS to issue user delegation SAS tokens.",
            unwrapped);
      }
      if (statusCode == 401) {
        return new BaseException(
            ErrorCode.FAILED_PRECONDITION,
            "Azure Storage rejected authentication while issuing a user delegation key. Verify"
                + " the configured Azure Entra credentials.",
            unwrapped);
      }
      if (statusCode == 403) {
        return new BaseException(
            ErrorCode.FAILED_PRECONDITION,
            "Azure Storage denied permission to issue a user delegation key. Verify that the"
                + " service principal has the Storage Blob Delegator role on the storage account.",
            unwrapped);
      }
      if (statusCode == 400) {
        return new BaseException(
            ErrorCode.INTERNAL,
            "Azure Storage rejected the user delegation key request as invalid.",
            unwrapped);
      }
      if (statusCode == 404) {
        return new BaseException(
            ErrorCode.FAILED_PRECONDITION,
            "Azure storage account was not found while issuing a user delegation key.",
            unwrapped);
      }
      if (statusCode == 408 || statusCode == 429 || statusCode >= 500) {
        return new BaseException(
            ErrorCode.UNAVAILABLE,
            "Azure Storage is temporarily unavailable while issuing a user delegation key. Try"
                + " again.",
            unwrapped);
      }
      return new BaseException(
          ErrorCode.INTERNAL,
          "Failed to obtain Azure user delegation key from Azure Storage.",
          unwrapped);
    }

    private static Throwable unwrapException(Throwable t) {
      Throwable current = t;
      for (int depth = 0; depth < MAX_CAUSE_CHAIN_DEPTH && current != null; depth++) {
        Throwable reactorUnwrapped = Exceptions.unwrap(current);
        if (reactorUnwrapped != current) {
          current = reactorUnwrapped;
          continue;
        }
        if ((current instanceof CompletionException
                || current instanceof ExecutionException
                || current.getClass() == RuntimeException.class)
            && current.getCause() != null
            && current.getCause() != current) {
          current = current.getCause();
          continue;
        }
        break;
      }
      return current;
    }

    private static <T extends Throwable> T findInCauseChain(Throwable t, Class<T> type) {
      Throwable current = t;
      for (int depth = 0; depth < MAX_CAUSE_CHAIN_DEPTH && current != null; depth++) {
        if (type.isInstance(current)) {
          return type.cast(current);
        }
        if (current.getCause() == current) {
          break;
        }
        current = current.getCause();
      }
      return null;
    }

    private static boolean isTransientNetworkFailure(Throwable t) {
      Throwable current = t;
      for (int depth = 0; depth < MAX_CAUSE_CHAIN_DEPTH && current != null; depth++) {
        if (current instanceof IOException
            || current instanceof UncheckedIOException
            || current instanceof TimeoutException
            || current instanceof ChannelException) {
          return true;
        }
        if (current.getCause() == current) {
          break;
        }
        current = current.getCause();
      }
      return false;
    }

    private record CachedUdk(UserDelegationKey key, long serveUntilEpochMs) {}

    /** Expires each cached UDK at its serve deadline, using {@link #clock} via Caffeine ticker. */
    private static final class UntilServeDeadline implements Expiry<String, CachedUdk> {
      @Override
      public long expireAfterCreate(String key, CachedUdk entry, long currentTimeNanos) {
        long ttlNanos = TimeUnit.MILLISECONDS.toNanos(entry.serveUntilEpochMs()) - currentTimeNanos;
        return Math.max(0L, ttlNanos);
      }

      @Override
      public long expireAfterUpdate(
          String key, CachedUdk entry, long currentTimeNanos, long currentDurationNanos) {
        return expireAfterCreate(key, entry, currentTimeNanos);
      }

      @Override
      public long expireAfterRead(
          String key, CachedUdk entry, long currentTimeNanos, long currentDurationNanos) {
        return currentDurationNanos;
      }
    }
  }
}
