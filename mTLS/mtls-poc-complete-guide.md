# Mutual TLS (mTLS) --- Complete Hands-on PoC

## 1. Objective and architecture

The objective was to implement mutual TLS authentication between two
Java Spring Boot microservices.

-   **Service A:** HTTPS client that calls Service B.
-   **Service B:** HTTPS server that requires a client certificate.
-   **Root CA:** Issues and signs certificates for both services.
-   **Keystore:** Stores a service's identity certificate and private
    key.
-   **Truststore:** Stores trusted CA certificates.

``` text
                  Bruno
                    |
                    | HTTP
                    v
          +---------------------+
          |      Service A      |
          |    Port: 9001       |
          | RestClient          |
          | Apache HttpClient 5 |
          | Keystore + Truststore
          +---------------------+
                    |
               HTTPS + mTLS
                    |
          +---------------------+
          |      Service B      |
          |    Port: 9002       |
          | HTTPS server        |
          | client-auth=need     |
          | Keystore + Truststore
          +---------------------+
```

Both services trust certificates issued by the same Root CA.

------------------------------------------------------------------------

## 2. Fundamental concepts

### 2.1 Certificate Authority (CA)

A Certificate Authority issues and signs digital certificates. A
certificate binds an identity to a public key, with the CA's signature
providing a basis for trust.

In this PoC, we created our own Root CA. In production, an organization
may use an enterprise CA or a trusted public CA.

### 2.2 Public key and private key

  -----------------------------------------------------------------------
  Key                                 Purpose
  ----------------------------------- -----------------------------------
  Private key                         Kept secret; used in cryptographic
                                      operations to prove possession of
                                      the key

  Public key                          Shared through the certificate;
                                      used for corresponding verification
                                      operations
  -----------------------------------------------------------------------

A service's private key must not be distributed to other services.

### 2.3 Certificate Signing Request (CSR)

A CSR contains the public key and identity information that a service
wants included in its certificate. The service generates its own private
key and CSR, then submits the CSR to the CA.

The private key is not included in the CSR.

### 2.4 X.509 certificate

An X.509 certificate is a digitally signed document that binds an
identity to a public key. It includes information such as:

-   Subject and issuer
-   Public key
-   Validity period
-   Serial number
-   Key usage and extended key usage
-   Subject Alternative Name (SAN), where applicable
-   CA signature

### 2.5 TLS and mTLS

TLS provides encryption, integrity and authentication.

-   **One-way TLS:** The client authenticates the server. The server
    does not require a client certificate.
-   **Mutual TLS:** The client authenticates the server, and the server
    authenticates the client.

------------------------------------------------------------------------

## 3. Step 1 --- Create the Root CA

Working directory:

``` text
D:\Practice\system-design-samples\mTLS\certificates
```

### 3.1 Generate the CA private key

``` bash
openssl genrsa -out ca.key 2048
```

-   `genrsa` generates an RSA private key.
-   `2048` is the key size in bits.
-   `ca.key` is the Root CA's private key.

The CA private key is highly sensitive. Anyone who obtains it may be
able to issue certificates trusted by services that trust this CA.

### 3.2 Generate the self-signed Root CA certificate

``` bash
MSYS_NO_PATHCONV=1 openssl req -x509 -new -nodes \
-key ca.key \
-sha256 \
-days 3650 \
-out ca.crt \
-subj "/CN=MyLocalRootCA/O=MTLS-PoC"
```

Meaning:

-   `req`: Certificate request/certificate generation command.
-   `-x509`: Generate a self-signed X.509 certificate.
-   `-new`: Generate a new request.
-   `-nodes`: Do not encrypt the generated private key with a
    passphrase.
-   `-key ca.key`: Use the CA private key.
-   `-sha256`: Use SHA-256 for the signature.
-   `-days 3650`: Certificate validity period.
-   `-out ca.crt`: Output certificate.
-   `-subj`: Set the certificate subject.

`MSYS_NO_PATHCONV=1` was needed because Git Bash was interpreting the
`/CN=...` subject string as a filesystem path.

Created files:

``` text
ca.key  -> Root CA private key
ca.crt  -> Root CA public certificate
```

The Root CA certificate is self-signed, so its subject and issuer
identify the same CA.

Verify:

``` bash
openssl x509 -in ca.crt -noout -subject -issuer
```

------------------------------------------------------------------------

## 4. Step 2 --- Generate Service B's server certificate

Service B is the HTTPS server. It needs a certificate to prove its
identity to clients.

### 4.1 Generate Service B's private key

``` bash
openssl genrsa -out server.key 2048
```

This creates Service B's private key. It must remain with Service B.

### 4.2 Generate the server CSR

``` bash
openssl req -new \
-key server.key \
-out server.csr \
-subj "/CN=localhost/O=MTLS-PoC"
```

The CSR contains Service B's public key and requested identity
information.

### 4.3 Create server certificate extensions

Create `server.ext`:

``` ini
basicConstraints=CA:FALSE
keyUsage=digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
subjectAltName=DNS:localhost,IP:127.0.0.1
```

  Extension            Meaning
  -------------------- ---------------------------------------------
  `CA:FALSE`           This certificate cannot act as a CA
  `digitalSignature`   Permits digital signature operations
  `keyEncipherment`    Permits key encipherment where applicable
  `serverAuth`         Intended for TLS server authentication
  `subjectAltName`     Identifies valid DNS names and IP addresses

**Why SAN matters:** When Service A connects to
`https://localhost:9002`, it checks that the server certificate is valid
for `localhost`. Modern hostname verification relies on SAN rather than
only the Common Name.

### 4.4 Sign the server CSR using the Root CA

``` bash
openssl x509 -req \
-in server.csr \
-CA ca.crt \
-CAkey ca.key \
-CAcreateserial \
-out server.crt \
-days 365 \
-sha256 \
-extfile server.ext
```

-   `-in server.csr`: CSR submitted by Service B.
-   `-CA ca.crt`: Root CA certificate.
-   `-CAkey ca.key`: Root CA private key used for signing.
-   `-CAcreateserial`: Create a serial-number file if needed.
-   `-out server.crt`: Issued server certificate.
-   `-extfile server.ext`: Apply the server certificate extensions.

The CA signs the certificate using its private key.

------------------------------------------------------------------------

## 5. Step 3 --- Generate Service A's client certificate

Service A is the mTLS client. It also needs its own private key and
certificate because Service B requires client authentication.

### 5.1 Generate Service A's private key

``` bash
openssl genrsa -out client.key 2048
```

This is Service A's private key.

### 5.2 Generate its CSR

``` bash
openssl req -new \
-key client.key \
-out client.csr \
-subj "/CN=service-a/O=MTLS-PoC"
```

The CSR contains Service A's public key and identity information.

### 5.3 Create client certificate extensions

Create `client.ext`:

``` ini
basicConstraints=CA:FALSE
keyUsage=digitalSignature
extendedKeyUsage=clientAuth
```

  Extension            Meaning
  -------------------- ----------------------------------------
  `CA:FALSE`           Cannot act as a CA
  `digitalSignature`   Permits digital signature operations
  `clientAuth`         Intended for TLS client authentication

The server certificate uses `serverAuth`; the client certificate uses
`clientAuth`. These extensions express the intended certificate purpose.

### 5.4 Sign the client CSR

``` bash
openssl x509 -req \
-in client.csr \
-CA ca.crt \
-CAkey ca.key \
-CAcreateserial \
-out client.crt \
-days 365 \
-sha256 \
-extfile client.ext
```

The same Root CA signs Service A's certificate. Both service
certificates now chain to a common trusted issuer.

------------------------------------------------------------------------

## 6. Step 4 --- Verify both certificates

Verify the server certificate:

``` bash
openssl verify -CAfile ca.crt server.crt
```

Expected:

``` text
server.crt: OK
```

Verify the client certificate:

``` bash
openssl verify -CAfile ca.crt client.crt
```

Expected:

``` text
client.crt: OK
```

Conceptually:

``` text
             MyLocalRootCA
                   |
           +-------+-------+
           |               |
       server.crt       client.crt
           |               |
       Service B        Service A
```

Both certificates are signed by the same CA.

**Important:** Successful chain verification does not, by itself,
establish hostname validity, certificate-purpose validity or application
authorization. Those are additional checks.

------------------------------------------------------------------------

## 7. Step 5 --- Create PKCS12 keystores and truststores

We converted the PEM certificate/key files into PKCS12 stores for Java
applications.

PKCS12 is a standard binary container format.

### 7.1 What is a keystore?

A keystore contains a service's identity material.

**Service A keystore:**

``` text
service-a-keystore.p12
    |
    +-- client private key
    +-- client certificate
    +-- CA certificate chain
```

Create it:

``` bash
openssl pkcs12 -export \
-in client.crt \
-inkey client.key \
-certfile ca.crt \
-name service-a \
-out service-a-keystore.p12
```

**Service B keystore:**

``` text
service-b-keystore.p12
    |
    +-- server private key
    +-- server certificate
    +-- CA certificate chain
```

Create it:

``` bash
openssl pkcs12 -export \
-in server.crt \
-inkey server.key \
-certfile ca.crt \
-name service-b \
-out service-b-keystore.p12
```

We used `changeit` as the local PoC password.

The important keystore contents are the service's private key and its
corresponding certificate. The CA certificate may be included as part of
the certificate chain.

### 7.2 What is a truststore?

A truststore contains certificates that the application trusts.

For this PoC, both services trust the Root CA.

``` text
service-a-truststore.p12
    |
    +-- ca.crt
```

``` text
service-b-truststore.p12
    |
    +-- ca.crt
```

Import the CA certificate using Java's `keytool`:

``` bash
keytool -importcert \
-alias my-root-ca \
-file ca.crt \
-keystore service-a-truststore.p12 \
-storetype PKCS12
```

Perform the equivalent operation for Service B's truststore.

### 7.3 Keystore versus truststore

  Aspect      Keystore                      Truststore
  ----------- ----------------------------- ------------------------
  Purpose     Establish own identity        Verify remote identity
  Contains    Private key and certificate   Trusted certificates
  Service A   Client identity               Trusted CA
  Service B   Server identity               Trusted CA

Memory aid:

-   **Keystore = Who am I?**
-   **Truststore = Whom do I trust?**

### 7.4 Verify the stores

Check Service A's keystore:

``` bash
keytool -list -v \
-storetype PKCS12 \
-keystore service-a-keystore.p12
```

Expected entry type:

``` text
PrivateKeyEntry
```

Check Service A's truststore:

``` bash
keytool -list -v \
-storetype PKCS12 \
-keystore service-a-truststore.p12
```

Expected entry type:

``` text
trustedCertEntry
```

Apply the same checks to Service B's stores.

On this Windows setup, `keytool` was run using its full path:

``` text
C:\Program Files\Java\jdk-27.0.1.1\bin\keytool.exe
```

------------------------------------------------------------------------

## 8. Step 6 --- Implement Service B

Service B acts as the HTTPS server and runs on port `9002`.

### 8.1 Copy certificate files

Copy these files into:

``` text
serviceB/src/main/resources/
```

``` text
service-b-keystore.p12
service-b-truststore.p12
```

### 8.2 Configure `application.properties`

``` properties
spring.application.name=service-b
server.port=9002

server.ssl.enabled=true

server.ssl.key-store=classpath:service-b-keystore.p12
server.ssl.key-store-type=PKCS12
server.ssl.key-store-password=changeit

server.ssl.trust-store=classpath:service-b-truststore.p12
server.ssl.trust-store-type=PKCS12
server.ssl.trust-store-password=changeit

server.ssl.client-auth=need
```

  Property                        Purpose
  ------------------------------- --------------------------------
  `server.port=9002`              Service B listens on port 9002
  `server.ssl.enabled=true`       Enables HTTPS
  `server.ssl.key-store`          Loads Service B's identity
  `server.ssl.trust-store`        Loads trusted CA certificates
  `server.ssl.client-auth=need`   Requires a client certificate

### 8.3 Understand `client-auth`

  Value    Behaviour
  -------- ------------------------------------------------
  `none`   No client certificate requested
  `want`   Client certificate requested but not mandatory
  `need`   Client certificate mandatory

We used `need` to enforce client certificate authentication.

### 8.4 Initial controller

``` java
@RestController
public class ServiceBController {

    @GetMapping("/api/hello")
    public String hello() {
        return "Hello from Service B. mTLS connection successful!";
    }
}
```

### 8.5 Test without a client certificate

We tested using Bruno, disabled its client certificate and called:

``` http
GET https://localhost:9002/api/hello
```

The error was:

``` text
TLSV1_ALERT_CERTIFICATE_REQUIRED
SSL alert number 116
```

This was expected. Service B rejected the connection during the TLS
handshake because the client did not present a certificate.

This was not an HTTP 401 or 403. The request did not reach the
controller.

------------------------------------------------------------------------

## 9. Step 7 --- Implement Service A

Service A acts as the HTTPS client and runs on port `9001`.

It does not need to expose an HTTPS endpoint for this exercise. It
receives Bruno requests over HTTP and calls Service B over HTTPS.

### 9.1 Copy certificate files

Copy these files into:

``` text
serviceA/src/main/resources/
```

``` text
service-a-keystore.p12
service-a-truststore.p12
```

### 9.2 Configure `application.properties`

``` properties
spring.application.name=service-a
server.port=9001

client.ssl.key-store=classpath:service-a-keystore.p12
client.ssl.key-store-type=PKCS12
client.ssl.key-store-password=changeit

client.ssl.trust-store=classpath:service-a-truststore.p12
client.ssl.trust-store-type=PKCS12
client.ssl.trust-store-password=changeit

service-b.url=https://localhost:9002
```

These are custom application properties. They do not configure Service
A's embedded Tomcat for HTTPS. We consume them when constructing the
outgoing HTTP client.

### 9.3 Add Apache HttpClient 5

Add this dependency to `pom.xml`:

``` xml
<dependency>
    <groupId>org.apache.httpcomponents.client5</groupId>
    <artifactId>httpclient5</artifactId>
</dependency>
```

Spring's `RestClient` is an HTTP client abstraction. We need an
underlying transport that supports our custom SSL context. Apache
HttpClient 5 provides that transport.

### 9.4 Load the keystore and truststore

``` java
KeyStore keyStore = KeyStore.getInstance("PKCS12");

try (InputStream inputStream = keyStoreResource.getInputStream()) {
    keyStore.load(inputStream, keyStorePassword.toCharArray());
}

KeyStore trustStore = KeyStore.getInstance("PKCS12");

try (InputStream inputStream = trustStoreResource.getInputStream()) {
    trustStore.load(inputStream, trustStorePassword.toCharArray());
}
```

This loads Service A's identity material and trusted CA certificates.

### 9.5 Create the SSLContext

``` java
SSLContext sslContext = SSLContexts.custom()
        .loadKeyMaterial(keyStore, keyStorePassword.toCharArray())
        .loadTrustMaterial(trustStore, null)
        .build();
```

This is the central part of the client-side mTLS configuration.

-   `loadKeyMaterial()`: Loads Service A's private key and certificate
    so it can present its identity during the TLS handshake.
-   `loadTrustMaterial()`: Loads the CA certificates Service A trusts so
    it can validate Service B's certificate chain.
-   `SSLContext`: Combines the identity and trust configuration for the
    TLS transport.

### 9.6 Configure Apache HttpClient and Spring RestClient

We configured an SSL socket factory using the SSL context and attached
it to the HTTP connection manager. The connection manager uses this TLS
configuration for HTTPS connections.

We then created a Spring `HttpComponentsClientHttpRequestFactory` around
the Apache HTTP client.

Finally, we created the `RestClient`:

``` java
RestClient restClient = RestClient.builder()
        .baseUrl("https://localhost:9002")
        .requestFactory(requestFactory)
        .build();
```

The resulting `RestClient` uses the configured mTLS transport.

**Security note:** We did not disable certificate or hostname
verification. Service A must validate Service B's certificate, including
the hostname SAN.

------------------------------------------------------------------------

## 10. Step 8 --- Create Service A's controller

The controller exposes an endpoint that invokes Service B.

``` java
@RestController
@RequestMapping("/api")
public class ServiceAController {

    private final RestClient restClient;

    public ServiceAController(RestClient serviceBRestClient) {
        this.restClient = serviceBRestClient;
    }

    @GetMapping("/call-service-b")
    public String callServiceB() {

        return restClient.get()
                .uri("/api/hello")
                .retrieve()
                .body(String.class);
    }
}
```

The request flow:

``` text
Bruno
  |
  | HTTP GET
  v
Service A:9001/api/call-service-b
  |
  | RestClient
  |
  | HTTPS + mTLS
  v
Service B:9002/api/hello
  |
  v
Response returned to Service A
  |
  v
Response returned to Bruno
```

------------------------------------------------------------------------

## 11. Step 9 --- Validate complete mTLS communication

We started both applications.

Service B startup:

``` text
Tomcat started on port 9002 (https)
```

Service A startup:

``` text
Tomcat started on port 9001 (http)
```

This is intentional. Service A accepts HTTP from Bruno but uses HTTPS
when calling Service B.

### Bruno request

``` http
GET http://localhost:9001/api/call-service-b
```

The call succeeded.

This demonstrated that Service A could establish a TLS connection to
Service B using its configured client identity and trust configuration.

### Interpreting the Tomcat log

Service B logged:

``` text
certificate type [UNDEFINED]
trust store [null]
```

These Tomcat connector log fields should not be interpreted alone as
proof of a missing truststore. Spring Boot can configure the connector's
SSL context directly. The actual handshake tests are stronger evidence
of the effective TLS behaviour.

------------------------------------------------------------------------

## 12. Step 10 --- Retrieve the authenticated client certificate

We modified Service B's controller to retrieve the peer certificate:

``` java
@GetMapping("/api/hello")
public String hello(HttpServletRequest request) {

    X509Certificate[] certificates =
        (X509Certificate[]) request.getAttribute(
            "jakarta.servlet.request.X509Certificate"
        );

    if (certificates == null || certificates.length == 0) {
        throw new IllegalStateException(
            "No client certificate found"
        );
    }

    return "Authenticated client: "
            + certificates[0].getSubjectX500Principal();
}
```

Imports:

``` java
import jakarta.servlet.http.HttpServletRequest;
import java.security.cert.X509Certificate;
```

During the TLS handshake:

1.  Service A presents its client certificate.
2.  Service B validates the certificate against its trusted CA.
3.  The TLS connection is established.
4.  The Servlet container makes the peer certificate available to the
    application.
5.  The controller retrieves it through the Servlet request attribute.

The actual response was:

``` text
Authenticated client: O=MTLS-PoC,
CN=service-a
```

This confirms that Service B can retrieve the authenticated client
certificate from the TLS session.

Service B is retrieving the peer certificate; it is not reading Service
A's keystore.

**Important:** Retrieving a certificate does not automatically authorize
the client to access every endpoint. Application-level authorization is
separate.

------------------------------------------------------------------------

## 13. Certificate and store inventory

  File                         Purpose
  ---------------------------- ---------------------------------------
  `ca.key`                     Root CA private key
  `ca.crt`                     Root CA certificate
  `server.key`                 Service B private key
  `server.csr`                 Service B certificate signing request
  `server.crt`                 Service B signed server certificate
  `server.ext`                 Server certificate extensions
  `client.key`                 Service A private key
  `client.csr`                 Service A certificate signing request
  `client.crt`                 Service A signed client certificate
  `client.ext`                 Client certificate extensions
  `service-a-keystore.p12`     Service A identity
  `service-a-truststore.p12`   Service A trusted CA
  `service-b-keystore.p12`     Service B identity
  `service-b-truststore.p12`   Service B trusted CA

------------------------------------------------------------------------

## 14. How the mTLS handshake works

This is the most important conceptual part of the exercise.

When Service A connects to Service B:

### Step 1: ClientHello

Service A initiates the TLS handshake. It sends a ClientHello containing
supported TLS versions, cipher suites and other handshake parameters.

### Step 2: ServerHello and server certificate

Service B responds with its ServerHello and server certificate. Service
A receives the certificate chain.

### Step 3: Server certificate validation

Service A validates:

-   Certificate signature and chain.
-   Trusted CA.
-   Certificate validity period.
-   Server authentication purpose.
-   Hostname against SAN.

Service A trusts the Root CA through its truststore.

### Step 4: Server requests client certificate

Because Service B is configured with:

``` properties
server.ssl.client-auth=need
```

it requests a client certificate.

### Step 5: Client presents its certificate

Service A sends its client certificate and proves possession of the
corresponding private key as part of the TLS handshake.

### Step 6: Server validates client certificate

Service B validates:

-   Client certificate signature and chain.
-   Trusted CA.
-   Validity period.
-   Client authentication purpose.

Service B uses its truststore for CA validation.

### Step 7: Handshake completes

Both sides complete the TLS handshake and establish encrypted
communication.

### Step 8: HTTP request is processed

Only after the TLS connection is established does Service B receive and
process the HTTP request.

**Key distinction:** TLS authentication happens before application-level
HTTP authorization.

------------------------------------------------------------------------

## 15. What we successfully demonstrated

  Capability                               Result
  ---------------------------------------- ------------
  Generate a Root CA                       Successful
  Generate server certificate              Successful
  Generate client certificate              Successful
  Sign certificates using CA               Successful
  Validate certificate chains              Successful
  Create PKCS12 keystores                  Successful
  Create PKCS12 truststores                Successful
  Configure Spring Boot HTTPS server       Successful
  Require client certificate               Successful
  Configure Java HTTPS client              Successful
  Configure Java SSLContext                Successful
  Call Service B using RestClient          Successful
  Reject missing client certificate        Successful
  Retrieve authenticated client identity   Successful

------------------------------------------------------------------------

## 16. Staff Engineer interview takeaways

### 16.1 Authentication versus authorization

mTLS authenticates the connecting service at the transport layer. It
does not automatically determine which business operations the service
can execute.

Authorization must be implemented separately.

### 16.2 Keystore versus truststore

A keystore represents the service's own identity. A truststore
represents the certificate authorities the service trusts.

### 16.3 Why both services need truststores

-   Service A must trust Service B's server certificate.
-   Service B must trust Service A's client certificate.

Mutual authentication requires both directions of certificate
validation.

### 16.4 Why certificate SAN matters

Hostname verification protects against connecting to a server presenting
a valid certificate for a different hostname. A trusted certificate
alone is not sufficient.

### 16.5 Why private keys must remain secret

The certificate is public; the private key is not. If an attacker
obtains a service's private key, they may impersonate that service until
the certificate is revoked or otherwise rendered untrusted.

### 16.6 Why certificate rotation matters

Certificates expire. Production systems need:

-   Automated certificate issuance.
-   Expiration monitoring.
-   Certificate rotation.
-   Secure private-key storage.
-   Revocation or trust-policy updates.
-   Reloading credentials without unnecessary service disruption.

### 16.7 Why mTLS is useful in microservices

mTLS provides workload identity and encrypted communication between
services. It is commonly used in zero-trust architectures, service
meshes and sensitive internal service-to-service communication.

------------------------------------------------------------------------

## 17. Remaining exercises for production-oriented understanding

  -----------------------------------------------------------------------
  Exercise                            What it teaches
  ----------------------------------- -----------------------------------
  Use a client certificate from a     CA trust validation
  different CA                        

  Use an expired certificate          Certificate validity enforcement

  Test hostname mismatch              Hostname verification

  Implement certificate-based         Authentication versus authorization
  authorization                       

  Rotate client certificates          Operational certificate lifecycle

  Introduce an intermediate CA        Certificate-chain validation

  Inspect TLS handshake using OpenSSL TLS protocol internals

  Deploy services on Kubernetes       Workload identity and
                                      service-to-service security

  Explore Istio/Linkerd mTLS          Service mesh implementation
  -----------------------------------------------------------------------

------------------------------------------------------------------------

## 18. Final mental model

Remember these four questions:

1.  **Who am I?** --- My certificate and private key in the keystore.
2.  **Who issued my identity?** --- The Certificate Authority.
3.  **Whom do I trust?** --- Certificates in my truststore.
4.  **Who is connecting to me?** --- The peer certificate authenticated
    during the TLS handshake.

If you understand these four questions, the relationship between CA,
certificates, private keys, keystores, truststores and mTLS becomes much
easier to reason about.
