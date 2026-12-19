package node.persistence;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

public class SqliteDatabase {

    private final String jdbcUrl;

    public SqliteDatabase(String dbPath) {
        this.jdbcUrl = "jdbc:sqlite:" + dbPath;
    }

    public Connection open() throws SQLException {
        return DriverManager.getConnection(jdbcUrl);
    }

    @FunctionalInterface
    public interface TransactionBody {
        void run(Connection conn) throws SQLException;
    }

    public void inTransaction(TransactionBody body) {
        try (Connection conn = open()) {
            conn.setAutoCommit(false);
            try {
                body.run(conn);
                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to run database transaction: " + e.getMessage(), e);
        }
    }
}