--  Licensed to the Apache Software Foundation (ASF) under one or more
--  contributor license agreements. See the NOTICE file distributed with this
--  work for additional information regarding copyright ownership. The ASF
--  licenses this file to you under the Apache License, Version 2.0 (the
--  "License"); you may not use this file except in compliance with the License.
--  You may obtain a copy of the License at
--
--  http://www.apache.org/licenses/LICENSE-2.0
--
--  Unless required by applicable law or agreed to in writing, software
--  distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
--  WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
--  License for the specific language governing permissions and limitations under
--  the License.

-- MySQL/MariaDB variant of createKnoxIDFTrustedOidcIssuersTable.sql:
-- * issuer_url uses a binary collation: the MySQL/MariaDB default collations are case- and accent-insensitive,
--   so issuers whose URLs differ only in case would collide.
-- * A key on issuer_url would exceed the 3072-byte InnoDB key limit (2048 utf8mb4 characters take up to
--   8192 bytes), so uniqueness is enforced on a SHA-256 hash of the URL, kept in sync by the database as a
--   stored generated column. RTRIM matches the trailing-space-insensitive comparison of the utf8mb4_bin
--   collation, so a lookup by issuer_url can never match more than one row.
-- * MariaDB does not allow a generated column in a primary key, hence the surrogate row_id.
-- * jwks_ca is a MEDIUMTEXT: TEXT holds 65,535 bytes, less than a JwksCa.MAX_LENGTH value with non-ASCII characters.
CREATE TABLE IF NOT EXISTS TRUSTED_OIDC_ISSUERS (
    row_id          BIGINT        NOT NULL AUTO_INCREMENT,
    issuer_url      VARCHAR(2048) NOT NULL,
    issuer_url_hash BINARY(32)    AS (UNHEX(SHA2(RTRIM(issuer_url), 256))) STORED,
    dynamic_jwks    BOOLEAN       DEFAULT false NOT NULL,
    registered_at   TIMESTAMP(6)  NOT NULL,
    registered_by   VARCHAR(2048),
    cluster_name    VARCHAR(256),
    jwks_ca         MEDIUMTEXT,
    PRIMARY KEY (row_id),
    CONSTRAINT UX_TRUSTED_OIDC_ISSUER UNIQUE (issuer_url_hash)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin
