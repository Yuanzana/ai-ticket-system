package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * V2：为「V1 之前就已存在」的库补齐索引与约束（全新库在 V1 建表时已带上，这里会直接跳过）。
 *
 * 用 Java 而不是 SQL 的原因：MySQL 不支持 CREATE INDEX IF NOT EXISTS，
 * 对已有库重复执行会报错；这里按 information_schema 逐个判断，天然幂等。
 *
 * 内容：
 * 1. user.username 唯一索引（存在重复账号时跳过并告警，不阻断启动）；
 * 2. ticket(submitter_id, create_time) 复合索引：员工视角列表免 filesort；
 * 3. knowledge(create_time) 索引：知识列表按创建时间排序免 filesort；
 * 4. vector_task(knowledge_id, op, content_hash) 唯一索引：Outbox 入队幂等的数据库兜底，
 *    建索引前先清理历史重复任务（同组保留 id 最小的一条）。
 */
public class V2__indexes_and_constraints extends BaseJavaMigration {

    private static final Logger log = LoggerFactory.getLogger(V2__indexes_and_constraints.class);

    @Override
    public void migrate(Context context) throws Exception {
        Connection conn = context.getConnection();
        String schema = conn.getCatalog();

        ensureUniqueUsername(conn, schema);
        ensureIndex(conn, schema, "ticket", "idx_submitter_create",
                "ALTER TABLE `ticket` ADD INDEX `idx_submitter_create` (`submitter_id`, `create_time`)");
        ensureIndex(conn, schema, "knowledge", "idx_knowledge_create_time",
                "ALTER TABLE `knowledge` ADD INDEX `idx_knowledge_create_time` (`create_time`)");
        dedupeVectorTasks(conn);
        ensureIndex(conn, schema, "vector_task", "uk_vector_task_kb_op_hash",
                "ALTER TABLE `vector_task` ADD UNIQUE INDEX `uk_vector_task_kb_op_hash` (`knowledge_id`, `op`, `content_hash`)");
    }

    private void ensureUniqueUsername(Connection conn, String schema) throws SQLException {
        if (indexExists(conn, schema, "user", "uk_user_username")) {
            return;
        }
        long duplicates;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) FROM (SELECT username FROM `user` GROUP BY username HAVING COUNT(*) > 1) d")) {
            rs.next();
            duplicates = rs.getLong(1);
        }
        if (duplicates > 0) {
            log.warn("user 表存在 {} 组重复 username，跳过唯一索引创建；请手动清理后重建", duplicates);
            return;
        }
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("ALTER TABLE `user` ADD UNIQUE INDEX `uk_user_username` (`username`)");
        }
        log.info("已创建索引 user.uk_user_username");
    }

    private void dedupeVectorTasks(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            int removed = st.executeUpdate(
                    "DELETE t FROM `vector_task` t JOIN ("
                            + " SELECT MIN(id) AS keep_id, knowledge_id, op, content_hash FROM `vector_task`"
                            + " WHERE content_hash IS NOT NULL GROUP BY knowledge_id, op, content_hash HAVING COUNT(*) > 1"
                            + ") d ON t.knowledge_id = d.knowledge_id AND t.op = d.op"
                            + "   AND t.content_hash = d.content_hash AND t.id <> d.keep_id");
            if (removed > 0) {
                log.info("已清理 vector_task 历史重复任务 {} 条", removed);
            }
        }
    }

    private boolean indexExists(Connection conn, String schema, String table, String indexName)
            throws SQLException {
        String sql = "SELECT COUNT(*) FROM information_schema.STATISTICS"
                + " WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND INDEX_NAME = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, schema);
            ps.setString(2, table);
            ps.setString(3, indexName);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1) > 0;
            }
        }
    }

    private void ensureIndex(Connection conn, String schema, String table, String indexName, String ddl)
            throws SQLException {
        if (indexExists(conn, schema, table, indexName)) {
            return;
        }
        try (Statement st = conn.createStatement()) {
            st.executeUpdate(ddl);
        }
        log.info("已创建索引 {}.{}", table, indexName);
    }

    @Override
    public Integer getChecksum() {
        // 固定校验和：本迁移按 information_schema 幂等执行，不随类内容变化而失效
        return 2_000_002;
    }
}
