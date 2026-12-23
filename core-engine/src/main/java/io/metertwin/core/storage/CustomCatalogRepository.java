package io.metertwin.core.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.metertwin.core.spi.CatalogItem;
import io.metertwin.core.spi.ProtocolFamily;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

@Repository
@RequiredArgsConstructor
public class CustomCatalogRepository {

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final ReentrantLock sqliteWriteLock;

    public List<CatalogItem> findAll() {
        return jdbc.sql("SELECT item_json FROM custom_catalog_items ORDER BY protocol ASC, code ASC")
                .query((rs, rowNum) -> readItem(rs.getString("item_json")))
                .list();
    }

    public List<CatalogItem> findByProtocol(ProtocolFamily family) {
        return jdbc.sql("SELECT item_json FROM custom_catalog_items WHERE protocol = :protocol ORDER BY code ASC")
                .param("protocol", family.name())
                .query((rs, rowNum) -> readItem(rs.getString("item_json")))
                .list();
    }

    public void upsert(CatalogItem item) {
        String id = itemId(item.protocol(), item.code());
        sqliteWriteLock.lock();
        try {
            jdbc.sql("""
                    INSERT INTO custom_catalog_items (id, protocol, code, item_json, updated_at)
                    VALUES (:id, :protocol, :code, :json, :updatedAt)
                    ON CONFLICT(id) DO UPDATE SET
                        item_json = excluded.item_json,
                        updated_at = excluded.updated_at
                    """)
                    .param("id", id)
                    .param("protocol", item.protocol().name())
                    .param("code", item.code())
                    .param("json", writeItem(item))
                    .param("updatedAt", System.currentTimeMillis())
                    .update();
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    public boolean delete(ProtocolFamily family, String code) {
        sqliteWriteLock.lock();
        try {
            int affected = jdbc.sql("DELETE FROM custom_catalog_items WHERE id = :id")
                    .param("id", itemId(family, code))
                    .update();
            return affected > 0;
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    public static String itemId(ProtocolFamily family, String code) {
        ProtocolFamily pf = family != null ? family : ProtocolFamily.DLMS_COSEM;
        return pf.name() + ":" + (code == null ? "" : code.trim());
    }

    private CatalogItem readItem(String json) {
        try {
            return objectMapper.readValue(json, CatalogItem.class);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to parse CatalogItem JSON", e);
        }
    }

    private String writeItem(CatalogItem item) {
        try {
            return objectMapper.writeValueAsString(item);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to serialize CatalogItem JSON", e);
        }
    }
}
