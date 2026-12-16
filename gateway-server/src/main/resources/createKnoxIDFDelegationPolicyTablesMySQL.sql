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

-- MySQL/MariaDB variant of createKnoxIDFDelegationPolicyTables.sql:
-- * All text columns use a binary collation: the MySQL/MariaDB default collations are case- and
--   accent-insensitive, so actors, users, groups and resources differing only in case would collide.
-- * Keys on actor_id, username, group_name and resource_uri would exceed the 3072-byte InnoDB key limit
--   (a utf8mb4 character takes up to 4 bytes), so uniqueness is enforced on a SHA-256 hash of the value,
--   kept in sync by the database as a stored generated column. RTRIM matches the trailing-space-insensitive
--   comparison of the utf8mb4_bin collation, so a lookup by actor_id can never match more than one row.
-- * MariaDB does not allow a generated column in a primary key, hence the surrogate row_id in the child tables.
-- * Foreign keys are declared at table level: MySQL 8.x parses but ignores inline column REFERENCES clauses,
--   and the code relies on ON DELETE CASCADE to remove the child rows of a policy.
CREATE TABLE IF NOT EXISTS DELEGATION_POLICIES (
    registration_id         VARCHAR(36)   NOT NULL,
    actor_authority         VARCHAR(20)   NOT NULL,
    actor_id                VARCHAR(2048) NOT NULL,
    actor_id_hash           BINARY(32)    AS (UNHEX(SHA2(RTRIM(actor_id), 256))) STORED,
    name                    VARCHAR(256),
    status                  VARCHAR(20)   DEFAULT 'active' NOT NULL,
    token_ttl_sec           INTEGER,
    description             VARCHAR(1024),
    created_by              VARCHAR(2048),
    created_at              TIMESTAMP(6)  NOT NULL,
    updated_at              TIMESTAMP(6)  NOT NULL,
    allow_headless_exchange BOOLEAN       DEFAULT FALSE NOT NULL,
    PRIMARY KEY (registration_id),
    CONSTRAINT UX_DELEGATION_ACTOR UNIQUE (actor_authority, actor_id_hash)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE IF NOT EXISTS DELEGATION_POLICY_USERS (
    row_id          BIGINT        NOT NULL AUTO_INCREMENT,
    registration_id VARCHAR(36)   NOT NULL,
    username        VARCHAR(2048) NOT NULL,
    username_hash   BINARY(32)    AS (UNHEX(SHA2(RTRIM(username), 256))) STORED,
    PRIMARY KEY (row_id),
    CONSTRAINT UX_DELEGATION_USER UNIQUE (registration_id, username_hash),
    FOREIGN KEY (registration_id) REFERENCES DELEGATION_POLICIES(registration_id) ON DELETE CASCADE
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE IF NOT EXISTS DELEGATION_POLICY_GROUPS (
    row_id          BIGINT        NOT NULL AUTO_INCREMENT,
    registration_id VARCHAR(36)   NOT NULL,
    group_name      VARCHAR(1023) NOT NULL,
    group_name_hash BINARY(32)    AS (UNHEX(SHA2(RTRIM(group_name), 256))) STORED,
    PRIMARY KEY (row_id),
    CONSTRAINT UX_DELEGATION_GROUP UNIQUE (registration_id, group_name_hash),
    FOREIGN KEY (registration_id) REFERENCES DELEGATION_POLICIES(registration_id) ON DELETE CASCADE
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE IF NOT EXISTS DELEGATION_POLICY_RESOURCES (
    row_id            BIGINT        NOT NULL AUTO_INCREMENT,
    registration_id   VARCHAR(36)   NOT NULL,
    resource_uri      VARCHAR(1023) NOT NULL,
    resource_uri_hash BINARY(32)    AS (UNHEX(SHA2(RTRIM(resource_uri), 256))) STORED,
    PRIMARY KEY (row_id),
    CONSTRAINT UX_DELEGATION_RESOURCE UNIQUE (registration_id, resource_uri_hash),
    FOREIGN KEY (registration_id) REFERENCES DELEGATION_POLICIES(registration_id) ON DELETE CASCADE
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE IF NOT EXISTS DELEGATION_POLICY_RESOURCE_SCOPES (
    row_id            BIGINT        NOT NULL AUTO_INCREMENT,
    registration_id   VARCHAR(36)   NOT NULL,
    resource_uri      VARCHAR(1023) NOT NULL,
    resource_uri_hash BINARY(32)    AS (UNHEX(SHA2(RTRIM(resource_uri), 256))) STORED,
    scope             VARCHAR(255)  NOT NULL,
    PRIMARY KEY (row_id),
    CONSTRAINT UX_DELEGATION_SCOPE UNIQUE (registration_id, resource_uri_hash, scope),
    FOREIGN KEY (registration_id, resource_uri_hash)
        REFERENCES DELEGATION_POLICY_RESOURCES(registration_id, resource_uri_hash) ON DELETE CASCADE
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
