package io.metertwin.core.catalog;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class CosemMetadataService {

    private final Map<Integer, Map<String, Object>> classById = new LinkedHashMap<>();
    private final List<Map<String, Object>> units;
    private final List<Map<String, Object>> dataTypes;

    @SuppressWarnings("unchecked")
    public CosemMetadataService(ObjectMapper mapper) {
        List<Map<String, Object>> u = List.of();
        List<Map<String, Object>> dt = List.of();
        try (InputStream in = new ClassPathResource("catalogs/dlms-cosem-classes.json").getInputStream()) {
            Map<String, Object> root = mapper.readValue(in, new TypeReference<>() {});
            List<Map<String, Object>> cls = (List<Map<String, Object>>) root.getOrDefault("classes", List.of());
            for (Map<String, Object> c : cls) {
                Object idObj = c.get("classId");
                if (idObj instanceof Number n) {
                    classById.put(n.intValue(), c);
                }
            }
            u = (List<Map<String, Object>>) root.getOrDefault("units", List.of());
            dt = (List<Map<String, Object>>) root.getOrDefault("dataTypes", List.of());
        } catch (Exception ignored) {
        }
        this.units = u;
        this.dataTypes = dt;
    }

    public Optional<Map<String, Object>> findClass(int classId) {
        return Optional.ofNullable(classById.get(classId));
    }

    public Map<String, Object> allEnums() {
        return Map.of(
                "classes", classById.values(),
                "units", units,
                "dataTypes", dataTypes
        );
    }
}
