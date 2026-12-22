# SAML 2.0 --- Complete Revision Guide

A practical revision guide based on the Keycloak Identity Provider
(IdP) + Spring Boot/Spring Security Service Provider (SP) proof of
concept.

------------------------------------------------------------------------

## 1. What is SAML?

**SAML (Security Assertion Markup Language) 2.0** is an XML-based
standard for exchanging authentication and authorization-related
information between an Identity Provider and a Service Provider.

It is commonly used for enterprise Single Sign-On (SSO).

### Main participants

  -----------------------------------------------------------------------
  Participant             Responsibility          In this PoC
  ----------------------- ----------------------- -----------------------
  User / Browser          Initiates access and    Browser
                          carries SAML messages   
                          between systems         

  Identity Provider (IdP) Authenticates the user  Keycloak
                          and issues a signed     
                          SAML assertion          

  Service Provider (SP)   Relies on the IdP       Spring Boot application
                          assertion to establish  
                          an application session  
  -----------------------------------------------------------------------

### SAML vs OAuth 2.0 vs OpenID Connect

  -----------------------------------------------------------------------
  Standard                Primary purpose         Typical use
  ----------------------- ----------------------- -----------------------
  SAML 2.0                Federated               Enterprise
                          authentication using    browser-based SSO
                          XML assertions          

  OAuth 2.0               Delegated authorization Allowing an application
                                                  to access an API

  OpenID Connect (OIDC)   Authentication built on Modern web/mobile login
                          OAuth 2.0               using ID tokens
  -----------------------------------------------------------------------

**Key distinction:** OAuth 2.0 is primarily an authorization framework.
OIDC adds an authentication layer. SAML is a federation protocol that
commonly carries authentication assertions in enterprise SSO.

------------------------------------------------------------------------

## 2. SP-initiated SAML login flow

The PoC uses **SP-initiated SSO**: the user first visits the Spring Boot
application, which redirects the browser to Keycloak.

1.  The user requests a protected resource from the Spring Boot
    application.
2.  Spring Security determines that the user is unauthenticated.
3.  Spring Security creates a SAML `AuthnRequest`.
4.  The SP signs the request using its private key, when request signing
    is configured.
5.  The browser sends the request to Keycloak.
6.  Keycloak validates the request using the SP's public certificate
    from SP metadata.
7.  Keycloak authenticates the user.
8.  Keycloak creates a SAML Response containing an Assertion.
9.  Keycloak signs the Response and/or Assertion according to its
    configuration.
10. The browser submits the SAML Response to the SP's Assertion Consumer
    Service (ACS) endpoint.
11. Spring Security validates the response/assertion, including relevant
    signatures and protocol conditions.
12. Spring Security creates an authenticated principal and stores the
    SecurityContext.
13. The browser can access authorized application resources.

### Simplified sequence diagram

``` text
Browser          Spring Boot SP             Keycloak IdP
   |                    |                         |
   |---- GET /admin --->|                         |
   |                    |                         |
   |<-- Redirect -------|                         |
   |     AuthnRequest   |                         |
   |---------------- AuthnRequest -------------->|
   |                    |                         |
   |                    |                 Authenticate user
   |                    |                         |
   |<--------------- SAML Response ---------------|
   |                    |                         |
   |---- POST SAMLResponse to ACS ---------------->|
   |                    |                         |
   |                    | Validate response       |
   |                    | Create Authentication   |
   |                    |                         |
   |<------ Redirect to application --------------|
   |                    |                         |
   |---- GET /admin --->|                         |
   |<------ 200 / 403 --|                         |
```

The browser is the front-channel transport in this flow. It carries the
SAML messages between the SP and IdP; it does not itself validate the
assertion.

### SP-initiated vs IdP-initiated

-   **SP-initiated:** The user starts at the application. The SP creates
    an AuthnRequest and can correlate the returned response with that
    request using `InResponseTo`.
-   **IdP-initiated:** The user starts at the IdP portal and selects an
    application. There may be no SP-generated AuthnRequest to correlate.

SP-initiated flows are generally easier to correlate and protect against
unsolicited responses. IdP-initiated SSO requires careful handling of
unsolicited responses and application-specific security checks.

------------------------------------------------------------------------

## 3. Important SAML URLs and identifiers in this PoC

  ------------------------------------------------------------------------------------------------------
  Item                                Value
  ----------------------------------- ------------------------------------------------------------------
  Keycloak version                    26.8.3

  Keycloak realm                      `saml-new`

  Keycloak host URL                   `http://localhost:9000`

  Spring Boot SP URL                  `http://localhost:8090`

  Spring Security registration ID     `keycloak`

  IdP metadata                        `http://localhost:9000/realms/saml-new/protocol/saml/descriptor`

  SP metadata                         `http://localhost:8090/saml2/service-provider-metadata/keycloak`

  SP Entity ID                        `http://localhost:8090/saml2/service-provider-metadata/keycloak`

  ACS URL                             `http://localhost:8090/login/saml2/sso/keycloak`
  ------------------------------------------------------------------------------------------------------

When Keycloak runs inside Docker and Spring Boot runs on the Windows
host, Keycloak can use:

``` text
http://host.docker.internal:8090/saml2/service-provider-metadata/keycloak
```

This allows the container to reach the SP metadata endpoint on the host.

### Entity ID vs ACS URL

These are different concepts:

-   **Entity ID:** Identifies the SAML entity (the SP or IdP). It is an
    identifier, not necessarily a URL that serves an application page.
-   **ACS URL:** The endpoint where the SP receives the SAML Response
    from the IdP.

In this PoC, the SP Entity ID happens to use the SP metadata URL. That
is a configuration choice, not a requirement that Entity ID and ACS URL
be the same.

### Metadata

SAML metadata is XML that describes an IdP or SP. It can include:

-   Entity ID.
-   Supported SAML bindings.
-   SSO and SLO endpoints.
-   Assertion Consumer Service endpoints.
-   Signing and encryption certificates.
-   Supported protocols and NameID formats.

Metadata establishes configuration and trust information between the
parties. It is not itself a user authentication token.

------------------------------------------------------------------------

## 4. Spring Security configuration

The PoC uses Spring Boot 4.2.1, Spring Security 7.2.1 and OpenSAML
5.2.3.

A simplified `application.yml` configuration:

``` yaml
server:
  port: 8090

spring:
  security:
    saml2:
      relyingparty:
        registration:
          keycloak:
            signing:
              credentials:
                - private-key-location: classpath:saml/sp-private.key
                  certificate-location: classpath:saml/sp-certificate.crt
            assertingparty:
              metadata-uri: http://localhost:9000/realms/saml-new/protocol/saml/descriptor
```

Security configuration enables SAML login and SP metadata:

``` java
.saml2Login(Customizer.withDefaults())
.saml2Metadata(Customizer.withDefaults())
```

The application also needs to permit access to the SP metadata endpoint
so that Keycloak can retrieve it.

### Important Spring Security concepts

-   **Relying Party Registration:** Holds the SP registration details
    and the asserting-party (IdP) details.
-   **Saml2AuthenticationRequest:** Represents the authentication
    request sent by the SP.
-   **Saml2Authentication:** Represents the authenticated SAML user
    after successful processing.
-   **OpenSaml5AuthenticationProvider:** Processes and validates SAML
    responses using OpenSAML.
-   **AuthenticationConverter:** Converts validated SAML information
    into Spring Security's `Authentication` representation.
-   **GrantedAuthority:** Represents an application permission or role
    used by Spring Security authorization.

------------------------------------------------------------------------

## 5. Certificates, signatures and trust

This was one of the most important debugging areas in the PoC.

### Two distinct trust directions

  -----------------------------------------------------------------------
  Direction         Signing party     Verifying party   Verification key
  ----------------- ----------------- ----------------- -----------------
  AuthnRequest      Spring Boot SP    Keycloak IdP      SP public
                                                        certificate

  SAML Response /   Keycloak IdP      Spring Boot SP    IdP public
  Assertion                                             signing
                                                        certificate
  -----------------------------------------------------------------------

Remember:

-   The private key signs.
-   The corresponding public certificate is shared with the other party.
-   The receiving party verifies the signature using the trusted public
    certificate.

### What happened in the PoC?

Initially, Keycloak reported:

``` text
invalid_signature
request validation failed
Invalid signature on document
```

The SP certificate fingerprint did not match the certificate Keycloak
was using.

The issue was resolved by enabling **Use Metadata Descriptor URL** in
the Keycloak client's Keys configuration and pointing it to the SP
metadata endpoint:

``` text
http://host.docker.internal:8090/saml2/service-provider-metadata/keycloak
```

Keycloak could then obtain the SP signing certificate from the SP
metadata.

Do not resolve this kind of problem by disabling signature validation.
The correct fix is to establish the intended certificate trust.

### Digital signature concepts

A typical XML signature contains:

-   `SignedInfo`: Describes the references and signature algorithms.
-   `CanonicalizationMethod`: Defines how XML is normalized before
    signing or verification.
-   `SignatureMethod`: Defines the signature algorithm.
-   `Reference`: Identifies the signed XML element.
-   `DigestMethod`: Defines the digest algorithm.
-   `DigestValue`: The digest of the referenced, canonicalized content.
-   `SignatureValue`: The cryptographic signature over canonicalized
    `SignedInfo`.
-   `KeyInfo`: May contain certificate or key information.

The PoC used RSA-SHA256 and SHA-256 digest algorithms.

XML signatures are more involved than signing a raw XML string because
XML canonicalization and reference transforms affect the bytes being
verified.

### Response signature vs Assertion signature

A SAML Response can contain a signature on the outer Response, the inner
Assertion, or both, depending on configuration.

The XML in the PoC contained signatures on both the Response and
Assertion. However, the presence of both signatures in the XML does not
by itself prove that the SP validated both. The Spring Security logs
explicitly evidenced successful Assertion signature validation.

When reviewing logs, distinguish: - A signature being present in the
XML. - A signature being cryptographically verified. - The signing
certificate being trusted. - The complete SAML response being accepted
after all protocol and assertion validations.

------------------------------------------------------------------------

## 6. Understanding the SAML Response and Assertion

The SAML Response is the protocol-level message returned by the IdP. It
contains a SAML Assertion, which carries statements about the
authenticated subject.

### Important Response fields

  -----------------------------------------------------------------------
  XML field                           Meaning
  ----------------------------------- -----------------------------------
  `ID`                                Unique identifier of the Response

  `Version`                           SAML protocol version, normally
                                      `2.0`

  `IssueInstant`                      Time at which the Response was
                                      issued

  `Destination`                       Intended endpoint receiving the
                                      Response

  `InResponseTo`                      ID of the AuthnRequest to which the
                                      Response relates

  `Issuer`                            Entity that issued the Response

  `Status`                            Result of the SAML protocol
                                      operation
  -----------------------------------------------------------------------

The PoC's Response had a successful status and an `InResponseTo` value
corresponding to the SP's AuthnRequest.

### Important Assertion fields

  -----------------------------------------------------------------------
  XML element                         Meaning
  ----------------------------------- -----------------------------------
  `Issuer`                            IdP that issued the Assertion

  `Subject`                           Identity the Assertion is about

  `NameID`                            Subject identifier

  `SubjectConfirmation`               How the subject can be confirmed

  `Conditions`                        Time and audience restrictions

  `AudienceRestriction`               Entity or entities allowed to
                                      consume the Assertion

  `AuthnStatement`                    Information about the
                                      authentication event

  `AttributeStatement`                Additional attributes/claims about
                                      the subject
  -----------------------------------------------------------------------

### NameID

The `NameID` identifies the subject. In the PoC, it was:

``` text
paddy@sap.com
```

The NameID format was unspecified. In a production integration, decide
deliberately whether the application should use an email address,
persistent identifier, transient identifier, or another supported
format.

Do not assume that email is always a stable or immutable user
identifier.

### SubjectConfirmation

The PoC used the bearer confirmation method:

``` text
urn:oasis:names:tc:SAML:2.0:cm:bearer
```

The bearer confirmation data included:

-   `InResponseTo`: The request being answered.
-   `Recipient`: The ACS endpoint.
-   `NotOnOrAfter`: The time after which the bearer confirmation is no
    longer valid.

### Conditions and time validity

The Assertion included:

-   `NotBefore`
-   `NotOnOrAfter`

These define the validity window for the Assertion.

The PoC's Assertion had a short validity window of approximately 60
seconds. Spring Security also applies configured clock-skew tolerance
when evaluating time conditions. A tolerance of five minutes in logs
should be understood as the configured allowance, not automatically as
evidence that the machine clocks are wrong.

Production systems should synchronize clocks and use appropriately short
assertion validity periods.

### AudienceRestriction

The Assertion's audience was the SP Entity ID:

``` text
http://localhost:8090/saml2/service-provider-metadata/keycloak
```

This prevents an Assertion intended for one SP from being accepted by a
different SP.

### AuthnStatement

The `AuthnStatement` contains information about the authentication
event, such as:

-   `AuthnInstant`: When the user authenticated.
-   `SessionNotOnOrAfter`: The IdP session's expiration boundary, when
    present.
-   `AuthnContext`: Information about the authentication context or
    method.

The IdP session lifetime and the SP's local application session lifetime
are related but distinct. Do not assume that one automatically controls
the other.

### AttributeStatement

The `AttributeStatement` carries additional user attributes, such as:

-   Department.
-   Email.
-   Groups.
-   Roles.
-   Tenant or organization identifiers.

In the PoC, Keycloak emitted repeated `Role` attributes, including
values such as:

``` text
view-profile
default-roles-saml-new
app-admin
uma_authorization
manage-account
offline_access
manage-account-links
```

The SAML assertion carried these attributes successfully. Spring
Security did not automatically convert the custom `Role` attribute into
application authorities.

------------------------------------------------------------------------

## 7. Keycloak configuration and role assignment

The PoC created a realm role called `app-admin`.

### Steps

1.  Open the `saml-new` realm.
2.  Navigate to **Realm roles**.
3.  Create the role `app-admin`.
4.  Navigate to **Users**.
5.  Open the test user.
6.  Go to **Role mapping**.
7.  Assign `app-admin` to the user.
8.  Log out and authenticate again.
9.  Inspect the SAML Response using SAML-tracer.
10. Confirm that `app-admin` appears in the `Role` attribute.

The SAML Response showed:

``` xml
<saml:Attribute Name="Role"
  NameFormat="urn:oasis:names:tc:SAML:2.0:attrname-format:basic">
  <saml:AttributeValue>app-admin</saml:AttributeValue>
</saml:Attribute>
```

This confirmed that Keycloak was emitting the role claim.

### Realm roles vs client roles

-   **Realm roles** are defined at the realm level and can be used
    across clients in that realm.
-   **Client roles** are scoped to a particular client and are useful
    for application-specific authorization.

For a real application, client roles can provide tighter role isolation.
The right choice depends on the organization's identity and
authorization model.

### Role mapper

A role mapper controls how Keycloak roles are represented in the SAML
assertion.

Check the mapper's: - Attribute name. - Attribute format. - Role
source. - Whether realm roles and/or client roles are included. -
Whether the mapper is attached to the correct client scope or client.

The Keycloak side of the PoC was working once `app-admin` appeared in
the SAML assertion.

------------------------------------------------------------------------

## 8. Authentication vs authorization

This distinction explains the `/admin` issue encountered in the PoC.

### Authentication

Authentication answers:

> Who is the user?

After successful SAML processing, Spring Security established an
authenticated principal:

``` text
Principal: paddy@sap.com
```

### Authorization

Authorization answers:

> What is this authenticated user allowed to do?

The debug endpoint showed:

``` text
Attributes: {
  Role=[
    view-profile,
    default-roles-saml-new,
    app-admin,
    uma_authorization,
    manage-account,
    offline_access,
    manage-account-links
  ]
}

Authorities: [
  ROLE_USER,
  FactorGrantedAuthority [authority=FACTOR_SAML_RESPONSE, ...]
]
```

This showed that the SAML attributes were present, but `app-admin` was
not a `GrantedAuthority`.

Therefore, the user was authenticated but did not have the authority
required by the `/admin` endpoint. Spring Security correctly returned
HTTP 403.

### Why the custom converter was needed

Spring Security does not automatically interpret every arbitrary SAML
attribute as an application authority.

The PoC added a custom authentication converter based on
`OpenSaml5AuthenticationProvider.ResponseAuthenticationConverter`. It
read the `Role` attribute and added the selected role values as
`SimpleGrantedAuthority` objects.

Conceptually:

``` text
SAML Assertion
      |
      v
Validated SAML response
      |
      v
Authentication converter
      |
      +--> Principal
      |
      +--> Attributes
      |
      +--> GrantedAuthorities
                 |
                 v
       Spring Security authorization
```

The provider was then registered with Spring Security's SAML login
configuration.

### `hasAuthority` vs `hasRole`

``` java
@PreAuthorize("hasAuthority('app-admin')")
```

Checks for the exact authority string:

``` text
app-admin
```

By contrast:

``` java
@PreAuthorize("hasRole('ADMIN')")
```

Normally checks for:

``` text
ROLE_ADMIN
```

because Spring Security applies the `ROLE_` prefix by default for
`hasRole`.

Do not mix these conventions accidentally.

### Method security

Enable method-level authorization:

``` java
@EnableMethodSecurity
```

Then protect the endpoint:

``` java
@PreAuthorize("hasAuthority('app-admin')")
@GetMapping("/admin")
public String admin() {
    return "Admin access granted";
}
```

### Important production security rule

Do not blindly convert every external role or attribute into an
application authority.

Use an explicit mapping or allowlist, for example:

``` text
Keycloak role: app-admin
        |
        v
Application authority: app-admin
```

This avoids unintentionally granting application permissions to
unrelated roles such as `offline_access` or `manage-account`.

For larger systems, consider: - Explicit role mapping. - Client-specific
roles. - A stable application authorization model. - Tenant-aware
authorization where relevant. - Auditing role changes and access
decisions.

------------------------------------------------------------------------

## 9. Debugging the PoC

### SAML-tracer

SAML-tracer is useful for inspecting browser-carried SAML messages.

In the trace, distinguish the following requests:

  -------------------------------------------------------------------------------------------
  Request                                                 Meaning
  ------------------------------------------------------- -----------------------------------
  `POST .../login-actions/authenticate?...`               Keycloak login form submission; not
                                                          the SAML Response

  Keycloak font or CSS requests                           UI assets

  `POST http://localhost:8090/login/saml2/sso/keycloak`   Browser POST carrying the SAML
                                                          Response to the SP ACS

  `GET http://localhost:8090/?continue`                   Navigation after authentication
  -------------------------------------------------------------------------------------------

The ACS POST is the key request to inspect when debugging the response.

### Useful logging configuration

``` yaml
logging:
  level:
    org.springframework.security.saml2: TRACE
    org.springframework.security.web: DEBUG
    org.opensaml: DEBUG
    org.apache.xml.security: DEBUG
```

Useful log search terms:

``` text
AuthnRequest
SignatureSigningParameters
Securing POST /login/saml2/sso
Verification successful
SignatureTrustEngine
SAML20AssertionValidator
Matched valid audience
Matched valid InResponseTo
Successfully processed SAML Response
Stored SecurityContextImpl
```

TRACE logs may expose assertions and personally identifiable
information. Use them only when needed, preferably in a local
environment, and redact sensitive values before sharing logs.

### Common symptoms

  -----------------------------------------------------------------------
  Symptom                             Likely area to investigate
  ----------------------------------- -----------------------------------
  `invalid_signature`                 Signing certificate mismatch,
                                      incorrect metadata, signature
                                      configuration

  Login succeeds but `/admin` returns Missing or incorrectly mapped
  403                                 `GrantedAuthority`

  `/login?error`                      Response validation, request
                                      correlation, metadata, session or
                                      browser state

  Audience validation failure         Assertion audience does not match
                                      the SP Entity ID

  Recipient validation failure        SubjectConfirmation recipient does
                                      not match the ACS

  `InResponseTo` failure              Response does not correlate with
                                      the outstanding AuthnRequest

  Expired/not-yet-valid assertion     Time conditions, clock
                                      synchronization, clock-skew
                                      configuration

  Metadata endpoint unavailable       Endpoint configuration, access
                                      rules, host/container networking
  -----------------------------------------------------------------------

The PoC's login worked in an Incognito window when it had previously
failed in the normal browser. Stale browser state or cookies were a
plausible explanation, but that observation alone does not prove the
exact cause.

### A useful debugging sequence

1.  Confirm that the SP metadata endpoint is reachable from Keycloak.
2.  Confirm that the IdP metadata endpoint is reachable from Spring
    Boot.
3.  Compare the SP signing certificate fingerprint with the certificate
    Keycloak trusts.
4.  Inspect the AuthnRequest and verify its issuer, destination and
    signature configuration.
5.  Inspect the SAML Response at the ACS endpoint.
6.  Verify issuer, signature, audience, recipient, `InResponseTo` and
    time conditions.
7.  Inspect the authenticated principal and its attributes.
8.  Inspect the resulting `GrantedAuthority` collection.
9.  Test the endpoint authorization rule.
10. Repeat with a user who does not have the required role.

------------------------------------------------------------------------

## 10. Security considerations for production SAML

A working local PoC is not automatically production-ready.

### Signature validation

-   Validate signatures using trusted IdP certificates.
-   Validate signed AuthnRequests at the IdP when request signing is
    required.
-   Do not disable signature validation to work around certificate
    errors.
-   Understand whether the Response, Assertion, or both are signed and
    which signatures the SP actually validates.

### Protocol and assertion validation

Validate the relevant fields, including:

-   Issuer.
-   Destination.
-   Recipient.
-   Audience.
-   `InResponseTo`, where applicable.
-   `NotBefore`.
-   `NotOnOrAfter`.
-   Subject confirmation.
-   Response status.
-   Signature trust.

### Replay protection

A captured valid SAML Response should not be reusable indefinitely.

Use replay detection for assertion/response identifiers and enforce
short validity windows. Ensure that the framework's replay protections
are correctly configured and retained across the deployment topology.

### XML Signature Wrapping

XML Signature Wrapping (XSW) attacks exploit differences between the XML
element that is signed and the element the application ultimately
consumes.

Use a mature SAML implementation, keep dependencies updated, and ensure
that the application consumes the exact validated assertion rather than
selecting an untrusted duplicate element.

### Transport and session security

-   Use HTTPS in production.
-   Protect session cookies with appropriate `Secure`, `HttpOnly` and
    `SameSite` settings.
-   Review CSRF behavior for the SAML ACS POST endpoint; configure
    narrowly and deliberately rather than disabling CSRF globally.
-   Protect session identifiers and use appropriate session fixation
    defenses.
-   Avoid leaking SAML messages or assertions into logs.

### Certificate lifecycle

Plan for: - Certificate expiration monitoring. - Certificate rotation. -
Metadata refresh. - Overlapping old/new certificates during planned
rotation. - Trust-store updates. - Emergency certificate replacement.

### Authorization

-   Map only approved roles/claims.
-   Apply least privilege.
-   Separate authentication from authorization.
-   Consider tenant boundaries in multi-tenant applications.
-   Audit sensitive authorization decisions.

### Single Logout (SLO)

SAML Single Logout can coordinate logout across the SP and IdP, but it
is more complex than local application logout.

Review: - `LogoutRequest`. - `LogoutResponse`. - SLO endpoints and
bindings. - Session correlation. - Signature requirements. - Behavior
when one participant is unavailable.

Do not assume that logging out of the local Spring Boot application
automatically terminates the Keycloak SSO session.

------------------------------------------------------------------------

## 11. PoC completion checklist

### Identity Provider --- Keycloak

-   [x] Run Keycloak locally.
-   [x] Create the `saml-new` realm.
-   [x] Configure the SAML client.
-   [x] Configure the SP metadata URL.
-   [x] Configure the SP signing certificate trust.
-   [x] Create a test user.
-   [x] Create the `app-admin` role.
-   [x] Assign the role to the user.
-   [x] Confirm the role appears in the SAML assertion.

### Service Provider --- Spring Boot

-   [x] Configure SAML relying-party registration.
-   [x] Configure IdP metadata.
-   [x] Configure SP signing credentials.
-   [x] Enable SAML login.
-   [x] Expose SP metadata.
-   [x] Complete SP-initiated login.
-   [x] Inspect the SAML Response.
-   [x] Validate the Assertion signature.
-   [x] Inspect principal attributes.
-   [x] Implement role-to-authority conversion.
-   [x] Enable method security.
-   [x] Protect `/admin` with `@PreAuthorize`.
-   [x] Confirm that the admin user can access `/admin`.

### Recommended negative tests

-   [ ] Remove `app-admin` from the user and re-authenticate.
-   [ ] Confirm that the user can access a normal user endpoint but
    receives 403 from `/admin`.
-   [ ] Test an unknown or untrusted signing certificate in a safe local
    environment.
-   [ ] Test an incorrect audience.
-   [ ] Test an incorrect recipient.
-   [ ] Test an expired assertion.
-   [ ] Test a response with an invalid or mismatched `InResponseTo`.
-   [ ] Verify that a replayed response is rejected.
-   [ ] Test logout behavior separately from login.

------------------------------------------------------------------------

## 12. Staff Engineer / Architect interview questions

Be prepared to explain the protocol and defend the design decisions, not
just describe the configuration.

### Fundamentals

1.  What problem does SAML solve?
2.  What are the roles of the IdP, SP and browser?
3.  What is the difference between SAML, OAuth 2.0 and OIDC?
4.  What is the difference between SP-initiated and IdP-initiated SSO?
5.  What is the purpose of SAML metadata?

### Protocol and validation

6.  Walk through an SP-initiated SAML login.
7.  What is the difference between a SAML Response and an Assertion?
8.  What are Entity ID and ACS URL?
9.  What are `Destination`, `Recipient`, `Audience` and `InResponseTo`?
10. What do `NotBefore` and `NotOnOrAfter` protect against?
11. What is the purpose of `SubjectConfirmation`?
12. Why might both a Response and Assertion be signed?
13. What is XML canonicalization?
14. What is XML Signature Wrapping?
15. How do you prevent assertion replay?

### Cryptography and trust

16. Which key signs an AuthnRequest?
17. Which certificate does the IdP use to validate the SP's request?
18. Which key signs the SAML Response or Assertion?
19. Which certificate does the SP use to validate the IdP's signature?
20. How would you rotate signing certificates without causing downtime?
21. What would you investigate for an `invalid_signature` error?

### Spring Security and authorization

22. How does Spring Security process a SAML Response?
23. What is a Relying Party Registration?
24. What does `OpenSaml5AuthenticationProvider` do?
25. Why might SAML attributes not appear as `GrantedAuthority` values?
26. What is the difference between `hasAuthority` and `hasRole`?
27. How would you prevent an external IdP role from accidentally
    granting excessive application privileges?
28. How would you model tenant-specific roles?

### Architecture and operations

29. How would you support multiple IdPs?
30. How would you support multiple SP registrations or tenants?
31. What happens if the IdP is unavailable?
32. How would you monitor SAML authentication failures?
33. How would you troubleshoot intermittent assertion expiry?
34. How would you implement Single Logout?
35. How would you handle certificate rotation and metadata refresh in a
    distributed deployment?
36. What changes are required to move this local PoC to production?

------------------------------------------------------------------------

## 13. Five-minute revision sheet

  Concept                  Remember
  ------------------------ -----------------------------------------------------------
  SAML                     XML-based identity federation / enterprise SSO
  IdP                      Authenticates user and issues assertion
  SP                       Consumes assertion and creates application authentication
  AuthnRequest             SP asks IdP to authenticate the user
  SAML Response            Protocol response sent by IdP
  Assertion                Identity and claims about the subject
  Entity ID                Identifies a SAML entity
  ACS                      SP endpoint that receives the SAML Response
  Metadata                 Describes endpoints, bindings and certificates
  SP private key           Signs AuthnRequest
  SP public certificate    IdP uses it to verify SP request signature
  IdP private key          Signs Response/Assertion
  IdP public certificate   SP uses it to verify IdP signature
  Audience                 Identifies the intended SP
  Recipient                Identifies the intended ACS endpoint
  InResponseTo             Correlates response with request
  Conditions               Restrict assertion validity
  NameID                   Identifies the subject
  AttributeStatement       Carries claims such as roles
  GrantedAuthority         Spring Security permission used for authorization
  `hasAuthority`           Exact authority match
  `hasRole`                Checks the role with the configured role prefix
  401 / unauthenticated    Authentication is absent or unsuccessful
  403 / forbidden          Authentication may exist, but access is denied

### The most important lesson from the PoC

A successful SAML login does not automatically mean that application
authorization is configured correctly.

The complete path is:

``` text
Keycloak authenticates user
        |
        v
Keycloak issues signed SAML Assertion
        |
        v
Spring Security validates SAML response/assertion
        |
        v
Spring Security creates authenticated principal
        |
        v
Application maps approved claims to authorities
        |
        v
Authorization rules evaluate authorities
        |
        v
Endpoint returns 200 or 403
```

------------------------------------------------------------------------

## 14. Suggested next exercises

To deepen the PoC beyond the successful login and role-mapping path:

1.  **Negative authorization test:** Remove `app-admin` and verify
    `/admin` returns 403.
2.  **Audience validation test:** Understand the failure when the
    audience does not match the SP Entity ID.
3.  **Replay protection:** Investigate how the framework tracks
    assertion/response identifiers and how that works across multiple
    application instances.
4.  **Certificate rotation:** Configure overlapping signing certificates
    and test metadata refresh.
5.  **Single Logout:** Implement and trace an SP-initiated logout flow.
6.  **Multiple IdPs:** Configure a second relying-party registration and
    understand how the application chooses the correct registration.
7.  **Production deployment:** Move from HTTP localhost to HTTPS and
    review proxy headers, public URLs, session cookies and metadata
    publication.

------------------------------------------------------------------------

## Final mental model

Think of SAML as a **federated trust protocol**:

-   Metadata tells each party where the other party is and which
    certificates it trusts.
-   The SP requests authentication.
-   The IdP authenticates the user and issues a signed assertion.
-   The SP validates the assertion and establishes an authenticated
    session.
-   The application maps trusted claims into its own authorization
    model.

The IdP establishes the user's identity. The SP remains responsible for
deciding what that identity is allowed to do inside the application.
