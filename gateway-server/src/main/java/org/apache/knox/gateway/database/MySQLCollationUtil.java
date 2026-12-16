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

import org.apache.knox.gateway.GatewayMessages;
import org.apache.knox.gateway.i18n.messages.MessagesFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Changes character columns of MySQL/MariaDB tables to a binary collation.
 * <p>
 * The default collations of MySQL and MariaDB (e.g. utf8mb4_0900_ai_ci, utf8mb4_general_ci, utf8mb4_uca1400_ai_ci)
 * are case- and accent-insensitive, and primary and unique keys compare values with the collation of their columns.
 * Values that only differ in case or accents, such as "comment" and "Comment", therefore collide on those keys.
 * A binary collation compares the values byte by byte, like the other supported databases do.
 */
public final class MySQLCollationUtil {
    private static final GatewayMessages LOG = MessagesFactory.get(GatewayMessages.class);

    private static final String GET_COLUMN_SQL = "SELECT COLUMN_TYPE, CHARACTER_SET_NAME, COLLATION_NAME, IS_NULLABLE FROM information_schema.COLUMNS"
        + " WHERE TABLE_SCHEMA = DATABASE() AND UPPER(TABLE_NAME) = ? AND UPPER(COLUMN_NAME) = ?";
    private static final Pattern CHARACTER_COLUMN_TYPE_PATTERN = Pattern.compile("(?i)(var)?char\\(\\d+\\)");
    private static final Pattern IDENTIFIER_PATTERN = Pattern.compile("\\w+");

    private MySQLCollationUtil() {
    }

    /**
     * Changes {@code tableName.columnName} to the binary collation of its own character set, keeping its type and
     * nullability, unless it already has a binary collation. The column must not have a default value or a comment,
     * because the statement does not carry them over.
     * <p>
     * This is best effort: a failure is logged, together with the statement to run manually, but not thrown, so
     * that it cannot prevent the gateway from starting. Changing the collation of a column rebuilds its table, which
     * blocks writes to the table while it runs, and requires the ALTER privilege.
     */
    public static void ensureBinaryCollation(DataSource dataSource, String tableName, String columnName) {
        final String collation;
        final String alterSql;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement getColumnStatement = connection.prepareStatement(GET_COLUMN_SQL)) {
            getColumnStatement.setString(1, tableName.toUpperCase(Locale.ROOT));
            getColumnStatement.setString(2, columnName.toUpperCase(Locale.ROOT));
            try (ResultSet rs = getColumnStatement.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
                collation = rs.getString("COLLATION_NAME");
                alterSql = getBinaryCollationSql(tableName, columnName, rs.getString("COLUMN_TYPE"), rs.getString("CHARACTER_SET_NAME"),
                    collation, "YES".equalsIgnoreCase(rs.getString("IS_NULLABLE")));
            }
        } catch (SQLException | IllegalArgumentException e) {
            LOG.failedToCheckColumnCollation(tableName, columnName, e.getMessage(), e);
            return;
        }
        if (alterSql == null) {
            return;
        }

        LOG.changingColumnCollation(tableName, columnName, collation);
        try (Connection connection = dataSource.getConnection(); Statement alterStatement = connection.createStatement()) {
            alterStatement.execute(alterSql);
            LOG.changedColumnCollation(tableName, columnName);
        } catch (SQLException e) {
            LOG.failedToChangeColumnCollation(tableName, columnName, e.getMessage(), alterSql, e);
        }
    }

    /**
     * Returns the statement that changes the column to the binary collation of its own character set, keeping its
     * type and nullability, or null if the column already has a binary collation (or no collation at all).
     */
    static String getBinaryCollationSql(String tableName, String columnName, String columnType, String characterSet, String collation,
                                        boolean nullable) {
        if (collation == null || collation.toLowerCase(Locale.ROOT).endsWith("_bin")) {
            return null;
        }
        if (!isIdentifier(tableName) || !isIdentifier(columnName) || !isIdentifier(characterSet)
            || columnType == null || !CHARACTER_COLUMN_TYPE_PATTERN.matcher(columnType).matches()) {
            throw new IllegalArgumentException("Unexpected definition of " + tableName + "." + columnName + ": " + columnType
                + " CHARACTER SET " + characterSet);
        }
        return "ALTER TABLE " + tableName + " MODIFY " + columnName + " " + columnType + " CHARACTER SET " + characterSet
            + " COLLATE " + characterSet + "_bin " + (nullable ? "NULL" : "NOT NULL");
    }

    private static boolean isIdentifier(String name) {
        return name != null && IDENTIFIER_PATTERN.matcher(name).matches();
    }
}
