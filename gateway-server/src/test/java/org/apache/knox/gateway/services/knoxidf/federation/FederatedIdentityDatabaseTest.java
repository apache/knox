/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with this
 * work for additional information regarding copyright ownership. The ASF
 * licenses this file to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */
package org.apache.knox.gateway.services.knoxidf.federation;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class FederatedIdentityDatabaseTest {

  private JdbcDataSource dataSource;
  // Keeps the in-memory database alive between the unpooled connections of each operation.
  private Connection keepAlive;

  @Before
  public void setUp() throws Exception {
    dataSource = new JdbcDataSource();
    // DATABASE_TO_UPPER=FALSE keeps unquoted identifiers as written and compares them case-sensitively,
    // like MySQL with lower_case_table_names=0 (the Linux default)
    dataSource.setURL("jdbc:h2:mem:federated_identity_db;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=FALSE");
    keepAlive = dataSource.getConnection();
  }

  @After
  public void tearDown() throws Exception {
    try (Statement stmt = keepAlive.createStatement()) {
      stmt.execute("DROP ALL OBJECTS");
    }
    keepAlive.close();
  }

  @Test
  public void testTablesAreFoundWithCaseSensitiveTableNames() throws Exception {
    new FederatedIdentityDatabase(dataSource, "h2");
    // a gateway restart must find the tables the first start created instead of creating them again
    final FederatedIdentityDatabase database = new FederatedIdentityDatabase(dataSource, "h2");

    final FederatedIdentity identity = new FederatedIdentity("user-id", "oidc", "subject", "https://issuer",
        Instant.now().truncatedTo(ChronoUnit.MILLIS), Collections.singletonMap("email", "user@example.com"));
    database.addFederatedIdentity(identity);

    final Optional<FederatedIdentity> found = database.findByProviderAndSubject("oidc", "https://issuer", "subject");
    assertTrue(found.isPresent());
    assertEquals(identity.getId(), found.get().getId());
    assertEquals("user@example.com", found.get().getAttribute("email"));
    assertEquals("user-id", database.findById(identity.getId()).map(FederatedIdentity::getUserId).orElse(null));
  }
}
