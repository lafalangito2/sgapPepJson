package pepjson;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.text.Normalizer;
import java.util.*;

/**
 * Transforma el atributo field_taxo_oep en función del acceso (field_taxo_acceso).
 *
 * Reglas:
 *  - Acceso SOLO "Estabilización":
 *      * OEP 2017/2019 -> [YYYY-ESTABILIZACIÓN, YYYY-ESTABILIZACIÓN-TREBEP]
 *      * OEP 2022/2023 -> [YYYY-ESTABILIZACIÓN]
 *      * Resto -> se conserva.
 *
 *  - Acceso MIXTO (contiene "ordinaria" y "estabilización"):
 *      * Se respeta el año ordinario y además se añaden los sufijos anteriores.
 *        Ej: 2017 -> [2017, 2017-ESTABILIZACIÓN, 2017-ESTABILIZACIÓN-TREBEP]
 *            2022 -> [2022, 2022-ESTABILIZACIÓN]
 *
 *  - Acceso NO estabilización:
 *      * OEP 2024 -> [2024, 2024-TREBEP]
 *      * Resto -> se conserva.
 */
public class t2_ProcesosSelectivosOepTransformer{

    public static void main(String[] rawArgs) throws Exception {
        String[] args = cleanArgs(rawArgs);

        boolean debug = false;
        List<String> positional = new ArrayList<>();

        for (String a : args) {
            if ("--debug".equalsIgnoreCase(a)) debug = true;
            else positional.add(a);
        }

        if (positional.size() < 2) {
            System.err.println("Uso: java t2_ProcesosSelectivosOepTransformer_CORREGIDO [--debug] <input_dataset.json> <output_dataset.json>");
            System.exit(1);
        }

        String inPath = positional.get(0);
        String outPath = positional.get(1);

        ObjectMapper mapper = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

        // El dataset original es un ARRAY de objetos
        List<Map<String, Object>> records = mapper.readValue(
                new File(inPath),
                new TypeReference<List<Map<String, Object>>>() {}
        );

        int changed = 0;
        int expanded = 0;

        for (Map<String, Object> rec : records) {
            String access = getAccess(rec);
            if (access == null) continue;

            // Normalizamos para contemplar tildes, mayúsculas, etc.
            // Ej: "Estabilización", "Estabilizacion", "Ordinaria y estabilización", ...
            String accessNorm = normalize(access);

            boolean isSoloEstabilizacion = "estabilizacion".equals(accessNorm);
            boolean isMixtoOrdinariaEstabilizacion =
                    accessNorm.contains("ordinaria") && accessNorm.contains("estabiliz");
            boolean isEstabilizacion = isSoloEstabilizacion || isMixtoOrdinariaEstabilizacion;

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> oepList = (List<Map<String, Object>>) rec.get("field_taxo_oep");
            if (oepList == null || oepList.isEmpty()) continue;

            List<Map<String, Object>> newOepList = new ArrayList<>();
            boolean anyChangeInRecord = false;
            boolean anyExpansionInRecord = false;

            for (Map<String, Object> oepObj : oepList) {
                if (oepObj == null) continue;
                String oepVal = asString(oepObj.get("oep"));
                if (oepVal == null) continue;

                String trimmed = oepVal.trim();

                if (isEstabilizacion) {
                    // Caso MIXTO: siempre conservamos el ordinario (una sola vez)
                    if (isMixtoOrdinariaEstabilizacion) {
                        newOepList.add(oepMap(trimmed));
                        // No marcamos cambio solo por añadir el mismo valor; el cambio real lo marcan los sufijos.
                    }

                    if ("2017".equals(trimmed) || "2019".equals(trimmed)) {
                        newOepList.add(oepMap(trimmed + "-ESTABILIZACIÓN"));
                        newOepList.add(oepMap(trimmed + "-ESTABILIZACIÓN-TREBEP"));
                        anyChangeInRecord = true;
                        anyExpansionInRecord = true;
                        continue;
                    }

                    if ("2022".equals(trimmed) || "2023".equals(trimmed)) {
                        newOepList.add(oepMap(trimmed + "-ESTABILIZACIÓN"));
                        anyChangeInRecord = true;
                        // También es expansión si venía un único elemento y ahora añadimos otro
                        if (isMixtoOrdinariaEstabilizacion) anyExpansionInRecord = true;
                        continue;
                    }

                    // Resto de años en estabilización: conservar.
                    // En mixto ya lo añadimos arriba; en solo estabilización lo añadimos aquí.
                    if (!isMixtoOrdinariaEstabilizacion) {
                        newOepList.add(oepMap(trimmed));
                    }
                    continue;
                }

                // NO estabilización
                if ("2024".equals(trimmed)) {
                    newOepList.add(oepMap("2024"));
                    newOepList.add(oepMap("2024-TREBEP"));
                    anyChangeInRecord = true;
                    anyExpansionInRecord = true;
                } else {
                    newOepList.add(oepMap(trimmed));
                }
            }

            // Deduplicar manteniendo el orden
            List<Map<String, Object>> deduped = dedupeOepList(newOepList);

            if (anyChangeInRecord) {
                rec.put("field_taxo_oep", deduped);
                changed++;
            }
            if (anyExpansionInRecord) expanded++;
        }

        File outFile = new File(outPath);
        File parent = outFile.getParentFile();
        if (parent != null) parent.mkdirs();

        mapper.writerWithDefaultPrettyPrinter().writeValue(outFile, records);

        if (debug) {
            System.out.println("DEBUG: registros leídos = " + records.size());
            System.out.println("DEBUG: registros modificados = " + changed);
            System.out.println("DEBUG: registros con expansión (añadidos TREBEP/duplicados) = " + expanded);
        }

        System.out.println("OK. Generado: " + outPath);
    }

    // -----------------------
    // Helpers
    // -----------------------

    private static String getAccess(Map<String, Object> rec) {
        Object f = rec.get("field_taxo_acceso");
        if (!(f instanceof List<?> list) || list.isEmpty()) return null;
        Object first = list.get(0);
        if (!(first instanceof Map<?, ?> m)) return null;

        @SuppressWarnings("unchecked")
        Map<String, Object> mm = (Map<String, Object>) m;

        // Preferimos el "access" del propio objeto. Si no viene, intentamos en "parent".
        String direct = asString(mm.get("access"));
        if (direct != null && !direct.trim().isEmpty()) return direct;

        Object parent = mm.get("parent");
        if (parent instanceof List<?> pl && !pl.isEmpty() && pl.get(0) instanceof Map<?, ?> pm) {
            @SuppressWarnings("unchecked")
            Map<String, Object> pmm = (Map<String, Object>) pm;
            return asString(pmm.get("access"));
        }
        return null;
    }

    /**
     * Normaliza texto para comparaciones: minúsculas + sin tildes/diacríticos.
     */
    private static String normalize(String s) {
        if (s == null) return "";
        String lower = s.trim().toLowerCase(Locale.ROOT);
        String n = Normalizer.normalize(lower, Normalizer.Form.NFD);
        return n.replaceAll("\\p{M}+", "");
    }

    private static Map<String, Object> oepMap(String value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("oep", value);
        return m;
    }

    private static List<Map<String, Object>> dedupeOepList(List<Map<String, Object>> list) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        List<Map<String, Object>> out = new ArrayList<>();

        for (Map<String, Object> m : list) {
            if (m == null) continue;
            String v = asString(m.get("oep"));
            if (v == null) continue;
            String key = v.trim();
            if (seen.add(key)) out.add(oepMap(key));
        }
        return out;
    }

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
            if (s.equals("\\\\")) continue;
            cleaned.add(s);
        }
        return cleaned.toArray(new String[0]);
    }
}
