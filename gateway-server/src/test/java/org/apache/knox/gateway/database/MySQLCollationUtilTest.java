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
package org.apache.knox.gateway.database;

import org.easymock.EasyMock;
import org.junit.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class MySQLCollationUtilTest {
    private static final String TABLE = "KNOX_TOKEN_METADATA";
    private static final String COLUMN = "md_name";

    @Test
    public void testBinaryCollationSqlKeepsColumnTypeCharacterSetAndNullability() {
        assertEquals("ALTER TABLE KNOX_TOKEN_METADATA MODIFY md_name varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL",
            MySQLCollationUtil.getBinaryCollationSql(TABLE, COLUMN, "varchar(32)", "utf8mb4", "utf8mb4_0900_ai_ci", false));
        assertEquals("ALTER TABLE KNOX_TOKEN_METADATA MODIFY md_name varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin NOT NULL",
            MySQLCollationUtil.getBinaryCollationSql(TABLE, COLUMN, "varchar(64)", "utf8mb3", "utf8mb3_general_ci", false));
        assertEquals("ALTER TABLE KNOX_TOKEN_METADATA MODIFY md_name char(32) CHARACTER SET latin1 COLLATE latin1_bin NULL",
            MySQLCollationUtil.getBinaryCollationSql(TABLE, COLUMN, "char(32)", "latin1", "latin1_swedish_ci", true));
    }

    @Test
    public void testNoBinaryCollationSqlIfAlreadyBinary() {
        assertNull(MySQLCollationUtil.getBinaryCollationSql(TABLE, COLUMN, "varchar(32)", "utf8mb4", "utf8mb4_bin", false));
        assertNull(MySQLCollationUtil.getBinaryCollationSql(TABLE, COLUMN, "varchar(32)", "utf8mb4", "utf8mb4_0900_bin", false));
        assertNull(MySQLCollationUtil.getBinaryCollationSql(TABLE, COLUMN, "varchar(32)", "utf8mb4", "UTF8MB4_BIN", false));
        // not a character column
        assertNull(MySQLCollationUtil.getBinaryCollationSql(TABLE, COLUMN, "varbinary(32)", null, null, false));
    }

    @Test
    public void testUnexpectedColumnDefinitionIsRejected() {
        assertThrows(IllegalArgumentException.class,
            () -> MySQLCollationUtil.getBinaryCollationSql(TABLE, COLUMN, "text", "utf8mb4", "utf8mb4_0900_ai_ci", false));
        assertThrows(IllegalArgumentException.class,
            () -> MySQLCollationUtil.getBinaryCollationSql(TABLE, COLUMN, "varchar(32)", "utf8mb4; DROP TABLE x", "utf8mb4_0900_ai_ci", false));
        assertThrows(IllegalArgumentException.class,
            () -> MySQLCollationUtil.getBinaryCollationSql("KNOX_TOKENS; DROP TABLE x", COLUMN, "varchar(32)", "utf8mb4", "utf8mb4_0900_ai_ci", false));
    }

    @Test
    public void testCaseInsensitiveCollationIsChanged() throws Exception {
        final Statement alterStatement = EasyMock.createMock(Statement.class);
        EasyMock.expect(alterStatement.execute("ALTER TABLE KNOX_TOKEN_METADATA MODIFY md_name varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL"))
            .andReturn(false);
        alterStatement.close();
        final DataSource dataSource = getDataSource("utf8mb4_0900_ai_ci", alterStatement, null);

        MySQLCollationUtil.ensureBinaryCollation(dataSource, TABLE, COLUMN);

        EasyMock.verify(alterStatement);
    }

    @Test
    public void testBinaryCollationIsNotChanged() throws Exception {
        // no connection is expected for an ALTER, so the mocks fail if one is attempted
        final DataSource dataSource = getDataSource("utf8mb4_bin", null, null);

        MySQLCollationUtil.ensureBinaryCollation(dataSource, TABLE, COLUMN);

        EasyMock.verify(dataSource);
    }

    @Test
    public void testFailingAlterIsNotThrown() throws Exception {
        final Statement alterStatement = EasyMock.createMock(Statement.class);
        EasyMock.expect(alterStatement.execute(EasyMock.anyString())).andThrow(new SQLException("ALTER command denied to user 'knox'"));
        alterStatement.close();
        final DataSource dataSource = getDataSource("utf8mb4_0900_ai_ci", alterStatement, null);

        MySQLCollationUtil.ensureBinaryCollation(dataSource, TABLE, COLUMN);

        EasyMock.verify(alterStatement);
    }

    @Test
    public void testFailingCollationCheckIsNotThrown() throws Exception {
        final DataSource dataSource = getDataSource(null, null, new SQLException("SELECT command denied to user 'knox'"));

        MySQLCollationUtil.ensureBinaryCollation(dataSource, TABLE, COLUMN);

        EasyMock.verify(dataSource);
    }

    /*
     * A data source whose first connection answers the column query (or fails it with queryError), and
     * whose second connection, if alterStatement is given, hands out that statement for the ALTER.
     */
    private static DataSource getDataSource(String collation, Statement alterStatement, SQLException queryError) throws SQLException {
        final PreparedStatement queryStatement = EasyMock.createNiceMock(PreparedStatement.class);
        if (queryError == null) {
            final ResultSet rs = EasyMock.createNiceMock(ResultSet.class);
            EasyMock.expect(rs.next()).andReturn(true);
            EasyMock.expect(rs.getString("COLUMN_TYPE")).andReturn("varchar(32)");
            EasyMock.expect(rs.getString("CHARACTER_SET_NAME")).andReturn("utf8mb4");
            EasyMock.expect(rs.getString("COLLATION_NAME")).andReturn(collation);
            EasyMock.expect(rs.getString("IS_NULLABLE")).andReturn("NO");
            EasyMock.replay(rs);
            EasyMock.expect(queryStatement.executeQuery()).andReturn(rs);
        } else {
            EasyMock.expect(queryStatement.executeQuery()).andThrow(queryError);
        }
        EasyMock.replay(queryStatement);

        final Connection queryConnection = EasyMock.createNiceMock(Connection.class);
        EasyMock.expect(queryConnection.prepareStatement(EasyMock.startsWith("SELECT COLUMN_TYPE"))).andReturn(queryStatement);
        EasyMock.replay(queryConnection);

        final DataSource dataSource = EasyMock.createMock(DataSource.class);
        EasyMock.expect(dataSource.getConnection()).andReturn(queryConnection);
        if (alterStatement != null) {
            final Connection alterConnection = EasyMock.createNiceMock(Connection.class);
            EasyMock.expect(alterConnection.createStatement()).andReturn(alterStatement);
            EasyMock.replay(alterConnection, alterStatement);
            EasyMock.expect(dataSource.getConnection()).andReturn(alterConnection);
        }
        EasyMock.replay(dataSource);
        return dataSource;
    }
}
