# 0007. Stateless JWT (HS256); 404, not 403, for other people's resources

**Status:** Accepted

## Context
Customers must reach only their own accounts; admins can reverse and reconcile. The project rules
allow Spring Security's OAuth2 Resource Server with Nimbus, an HMAC key from an environment variable,
and no external identity provider.

## Decision
- `POST /auth/login` returns a 15-minute HS256 JWT `{iss, sub: userId, roles: [ROLE], iat, exp}`.
  The decoder is pinned to HS256 and validates expiry, issuer, a UUID subject and exactly one known role.
- Secret from `TRUELEDGER_JWT_SECRET`, at least 32 bytes, or the app refuses to start.
- Passwords: BCrypt (12–72 characters, at most 72 bytes); unknown emails still run one BCrypt check so
  timing does not reveal which emails exist.
- Authorization in two layers: URL rules for roles (reversals, reconciliation, actuator → ADMIN), and
  ownership checks in the services with an explicit `Actor` (done after locking for money movements).
- Someone else's account or transaction answers **404 with the same body as a missing one**, so ids
  cannot be probed. 403 is used only for role rules.

## Consequences
- Stateless: no session store, CSRF protection not needed (tokens are not cookies).
- No revocation: a stolen token works until it expires (≤ 15 min). No refresh tokens.
- Symmetric key: anything that can verify tokens can also mint them. Fine for one service; with
  several, switch to RS256/ES256 with key rotation (`kid`).
- A role change takes effect at the next login (the role is read from the token, not the DB).

## Alternatives rejected
- Server-side sessions: state to share between instances; CSRF handling.
- 403 for foreign resources: confirms that the id exists.
- External IdP (Keycloak, Auth0): realistic for production, but heavy for a self-contained demo.
