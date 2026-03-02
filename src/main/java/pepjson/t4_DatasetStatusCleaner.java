package pepjson;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.text.Normalizer;
import java.util.*;

public class t4_DatasetStatusCleaner {

    public static void main(String[] rawArgs) throws Exception {
        String[] args = cleanArgs(rawArgs);

        boolean debug = false;
        List<String> positional = new ArrayList<>();
        for (String a : args) {
            if ("--debug".equalsIgnoreCase(a)) debug = true;
            else positional.add(a);
        }

        if (positional.size() < 2) {
            System.err.println("Uso: java DatasetStatusCleaner [--debug] <input_dataset.json> <output_dataset.json>");
            System.exit(1);
        }

        String inPath = positional.get(0);
        String outPath = positional.get(1);

        ObjectMapper mapper = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

        List<Map<String, Object>> dataset = mapper.readValue(
                new File(inPath),
                new TypeReference<List<Map<String, Object>>>() {}
        );

        int total = dataset.size();
        int removedUnified = 0;
        int removedPending = 0;
        int normalizedCount = 0;

        List<Map<String, Object>> kept = new ArrayList<>(dataset.size());

        for (Map<String, Object> rec : dataset) {
            StatusRefs refs = getStatusRefs(rec);

            // Si no hay status, lo conservamos (no eliminamos a ciegas)
            if (refs.allStatuses.isEmpty()) {
                kept.add(rec);
                continue;
            }

            boolean isUnified = refs.allStatuses.stream().anyMatch(t4_DatasetStatusCleaner::isUnifiedStatus);
            if (isUnified) {
                removedUnified++;
                continue;
            }

            boolean isPending = refs.allStatuses.stream().anyMatch(t4_DatasetStatusCleaner::isPendingConvocatoria);
            if (isPending) {
                removedPending++;
                continue;
            }

            // Normalizar status (status principal y parent)
            boolean changed = false;
            for (Map<String, Object> stObj : refs.statusObjects) {
                if (stObj == null) continue;
                Object raw = stObj.get("status");
                String s = asString(raw);
                if (s == null) continue;

                String newS = normalizeStatusText(s);
                if (!Objects.equals(s, newS)) {
                    stObj.put("status", newS);
                    changed = true;
                }

                // parent[0].status si existe
                Object parentObj = stObj.get("parent");
                if (parentObj instanceof List<?> pl && !pl.isEmpty() && pl.get(0) instanceof Map<?, ?> pm) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> parentMap = (Map<String, Object>) pm;
                    String ps = asString(parentMap.get("status"));
                    if (ps != null) {
                        String newPs = normalizeStatusText(ps);
                        if (!Objects.equals(ps, newPs)) {
                            parentMap.put("status", newPs);
                            changed = true;
                        }
                    }
                }
            }

            if (changed) normalizedCount++;

            kept.add(rec);
        }

        // Guardar
        File outFile = new File(outPath);
        File parent = outFile.getParentFile();
        if (parent != null) parent.mkdirs();

        mapper.writerWithDefaultPrettyPrinter().writeValue(outFile, kept);

        if (debug) {
            System.out.println("DEBUG: total entrada = " + total);
            System.out.println("DEBUG: eliminados (unificado con) = " + removedUnified);
            System.out.println("DEBUG: eliminados (pendiente convocatoria) = " + removedPending);
            System.out.println("DEBUG: normalizados (registros con cambios) = " + normalizedCount);
            System.out.println("DEBUG: total salida = " + kept.size());
        }

        System.out.println("OK. Generado: " + outPath);
    }

    // ----------------------------
    // Reglas de eliminación (robustas)
    // ----------------------------

    private static boolean isUnifiedStatus(String s) {
        String n = normKey(s);

        // Robustez:
        // - detecta "unificado con" directo
        // - detecta "unificad" + "oep"
        // - detecta "unificado" + "otra oep"
        boolean hasUnificadoCon = n.contains("unificado con");
        boolean hasUnificadAndOep = n.contains("unificad") && n.contains("oep");
        boolean hasOtraOep = n.contains("otra oep") && n.contains("unificad");

        return hasUnificadoCon || hasUnificadAndOep || hasOtraOep;
    }

    private static boolean isPendingConvocatoria(String s) {
        String n = normKey(s);
        // Acepta variaciones ligeras:
        // "pendiente de convocatoria", "pendiente convocatoria"
        return n.contains("pendiente") && n.contains("convocatoria");
    }

    // ----------------------------
    // Normalización de textos
    // ----------------------------

    private static String normalizeStatusText(String s) {
        if (s == null) return null;

        String trimmed = s.trim();
        String n = normKey(trimmed);

        // 1) "Finalizada gestión ..." => "Cierre"
        // (robusto: si contiene "finalizada" y "gestion")
        if (n.contains("finalizada") && n.contains("gestion")) {
            return "Cierre";
        }

        // 2) Cambios exactos (ignorando tildes/mayúsculas/puntuación)
        if (equalsNorm(n, "en plazo de presentacion autobaremo")) {
            return "En plazo de presentación de autobaremo";
        }

        if (equalsNorm(n, "lista definitiva de personas adjudicatarias")) {
            return "Listado definitivo de personas adjudicatarias";
        }

        if (equalsNorm(n, "lista provisional de personas adjudicatarias")) {
            return "Listado provisional de personas adjudicatarias";
        }

        if (equalsNorm(n, "lista provisional de personas admitidas y excluidas")) {
            return "Listado provisional de personas admitidas y excluidas";
        }

        if (equalsNorm(n, "lista provisional de personas que aprueban el ejercicio")) {
            return "Listado provisional de personas que aprueban el ejercicio";
        }

        // Si no aplica, devolver tal cual
        return trimmed;
    }

    private static boolean equalsNorm(String normA, String plainB) {
        return normA.equals(normKey(plainB));
    }

    // Normalización para comparaciones (sin tildes, lower, espacios colapsados)
    private static String normKey(String s) {
        String t = s == null ? "" : s.trim().toLowerCase(Locale.ROOT);

        // quitar tildes/diacríticos
        t = Normalizer.normalize(t, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");

        // colapsar espacios
        t = t.replaceAll("\\s+", " ");

        return t;
    }

    // ----------------------------
    // Extraer status(s) del registro
    // ----------------------------

    private static StatusRefs getStatusRefs(Map<String, Object> rec) {
        StatusRefs out = new StatusRefs();

        Object f = rec.get("field_taxo_estado");
        if (!(f instanceof List<?> list) || list.isEmpty()) return out;

        for (Object o : list) {
            if (!(o instanceof Map<?, ?> raw)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> stObj = (Map<String, Object>) raw;

            out.statusObjects.add(stObj);

            String status = asString(stObj.get("status"));
            if (status != null) out.allStatuses.add(status);

            Object parentObj = stObj.get("parent");
            if (parentObj instanceof List<?> pl && !pl.isEmpty() && pl.get(0) instanceof Map<?, ?> pm) {
                @SuppressWarnings("unchecked")
                Map<String, Object> parentMap = (Map<String, Object>) pm;
                String parentStatus = asString(parentMap.get("status"));
                if (parentStatus != null) out.allStatuses.add(parentStatus);
            }
        }

        return out;
    }

    private static class StatusRefs {
        List<Map<String, Object>> statusObjects = new ArrayList<>();
        List<String> allStatuses = new ArrayList<>();
    }

    // ----------------------------
    // Helpers
    // ----------------------------

    private static String asString(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o);
        return "null".equalsIgnoreCase(s) ? null : s;
    }

    private static String[] cleanArgs(String[] raw) {
        List<String> cleaned = new ArrayList<>();
        for (String a : raw) {
            if (a == null) continue;
            String s = a.trim();
            if (s.isEmpty()) continue;
            if (s.equals("\\")) continue;
            cleaned.add(s);
        }
        return cleaned.toArray(new String[0]);
    }
}
