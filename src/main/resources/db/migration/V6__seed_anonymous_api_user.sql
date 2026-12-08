-- =============================================================================
-- V6: placeholder API user, used until authentication exists (M10).
--
-- Why it is needed now:
--   idempotency_records.user_id is NOT NULL and UNIQUE(user_id, idempotency_key)
--   scopes keys per user. Making user_id nullable instead would be wrong: in
--   PostgreSQL NULLs are distinct in a UNIQUE index, so (NULL, 'key-1') could be
--   inserted twice and idempotency would silently stop working.
--
-- Until M10 every API request is attributed to this user (CurrentUser). From M10
-- the authenticated user is used and this row is no longer referenced by new data.
--
-- password_hash '!' is not a valid hash of anything (the same convention Unix uses
-- in /etc/shadow for locked accounts), so this user can never log in.
-- '.invalid' is a reserved top-level domain (RFC 2606): it can never be a real address.
-- =============================================================================

INSERT INTO users (email, password_hash, role)
VALUES ('anonymous@trueledger.invalid', '!', 'CUSTOMER');
