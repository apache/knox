/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.knox.gateway.services.token.impl;

import org.apache.commons.io.IOUtils;
import org.apache.knox.gateway.database.AbstractDataSourceFactory;
import org.apache.knox.gateway.database.DatabaseType;
import org.junit.Test;

import java.io.InputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TokenStateDatabaseTest {

  @Test
  public void testMySQLAndMariaDBCreateMetadataNamesWithBinaryCollation() throws Exception {
    assertEquals(AbstractDataSourceFactory.MYSQL_TOKEN_METADATA_TABLE_CREATE_SQL_FILE_NAME, DatabaseType.MYSQL.metadataTableSql());
    assertEquals(AbstractDataSourceFactory.MYSQL_TOKEN_METADATA_TABLE_CREATE_SQL_FILE_NAME, DatabaseType.MARIADB.metadataTableSql());
    try (InputStream is = getClass().getClassLoader().getResourceAsStream(AbstractDataSourceFactory.MYSQL_TOKEN_METADATA_TABLE_CREATE_SQL_FILE_NAME)) {
      assertNotNull(is);
      assertTrue(IOUtils.toString(is, UTF_8).contains("md_name varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL"));
    }
  }
}
