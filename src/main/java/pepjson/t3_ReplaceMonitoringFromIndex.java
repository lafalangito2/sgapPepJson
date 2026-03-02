package pepjson;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.util.*;

public class t3_ReplaceMonitoringFromIndex {

    // ----------------------------
    // Tipos auxiliares para stats del index
    // ----------------------------
    private static class CallIndexBuildResult {
        Map<String, Map<String, Object>> nidToCall = new HashMap<>();

        int indexTotal = 0;
        int indexMissingNid = 0;

        // "Convocatoria vacia" (segun pedis): ausente o lista vacia
        int indexConvocatoriaMissingOrEmptyList = 0;

        // Detalle adicional
        int indexConvocatoriaNotList = 0;
        int indexConvocatoriaHasSomeItems = 0;
        int indexConvocatoriaNoValidItem = 0;      // lista no vacia pero sin item usable
        int indexConvocatoriaHasValidItem = 0;     // lista con item usable
        int indexCallBuildable = 0;                // nid -> call creado
    }

    public static void main(String[] rawArgs) throws Exception {
        String[] args = cleanArgs(rawArgs);

        boolean debug = false;
        List<String> positional = new ArrayList<>();
        for (String a : args) {
            if ("--debug".equalsIgnoreCase(a)) debug = true;
            else positional.add(a);
        }

        if (positional.size() < 3) {
            System.err.println("Uso: java t3_ReplaceMonitoringFromIndex [--debug] <dataset_transformado.json> <index_con_nid.json> <out_dataset.json>");
            System.exit(1);
        }

        String datasetPath = positional.get(0);
        String indexPath = positional.get(1);
        String outPath = positional.get(2);

        ObjectMapper mapper = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

        // 1) Dataset (ARRAY de objetos)
        List<Map<String, Object>> dataset = mapper.readValue(
                new File(datasetPath),
                new TypeReference<List<Map<String, Object>>>() {}
        );

        // 2) Index con nid (MAP grande: clave -> objeto)
        Map<String, Map<String, Object>> indexRoot = mapper.readValue(
                new File(indexPath),
                new TypeReference<Map<String, Map<String, Object>>>() {}
        );

        // 3) Construir mapa nid -> monitoringNuevo (List<Map<String,Object>>)
        Map<String, List<Map<String, Object>>> nidToMonitoring = buildMonitoringIndex(indexRoot);

        // 4) Construir mapa nid -> callNuevo (Map<String,Object>) usando convocatoria + cuerpo/especialidad
        CallIndexBuildResult callIndex = buildCallIndex(indexRoot);

        // ----------------------------
        // Stats dataset
        // ----------------------------
        int total = 0;
        int datasetMissingNid = 0;

        // monitoring
        int monitoringReplaced = 0;
        int monitoringMissingIndex = 0;

        // call
        int callPresent = 0;
        int callMissing = 0;
        int callNull = 0;
        int callWasObject = 0;
        int callWasArray = 0;
        int callInvalidType = 0;

        int callEmptyInput = 0;
        int callFilledFromIndex = 0;
        int callFilledFromIndexWhenCallWasMissing = 0; // call no existia (key ausente) y se relleno desde convocatoria (index)
        int callFilledFromIndexWhenCallWasPresent = 0; // call existia pero estaba vacio y se relleno desde convocatoria (index)
        int callObjectConvertedToArray = 0;
        int callArraySanitized = 0;
        int callEmptyFinal = 0;

        for (Map<String, Object> rec : dataset) {
            total++;

            String nid = asString(rec.get("nid"));
            if (nid == null) {
                datasetMissingNid++;
                continue;
            }
            nid = nid.trim();

            // --- monitoring: reemplazar
            List<Map<String, Object>> newMon = nidToMonitoring.get(nid);
            if (newMon == null) {
                monitoringMissingIndex++;
                rec.put("monitoring", new ArrayList<>());
            } else {
                rec.put("monitoring", newMon);
                monitoringReplaced++;
            }

            // --- call: normalizar SIEMPRE a array, y rellenar solo si estaba vacio
            boolean hasCallKey = rec.containsKey("call");
            if (hasCallKey) callPresent++; else callMissing++;

            Object callObj = rec.get("call");
            if (callObj == null && hasCallKey) callNull++;
            if (callObj instanceof Map<?, ?>) callWasObject++;
            else if (callObj instanceof List<?>) callWasArray++;
            else if (callObj != null) callInvalidType++;

            boolean callEmptyBefore = isCallEmpty(callObj);
            if (callEmptyBefore) callEmptyInput++;

            // Convertir/normalizar el contenido a lista
            List<Map<String, Object>> normalizedCall = normalizeCallToList(callObj);
            if (callObj instanceof Map<?, ?>) callObjectConvertedToArray++;
            if (callObj instanceof List<?>) callArraySanitized++;

            if (callEmptyBefore) {
                Map<String, Object> newCall = callIndex.nidToCall.get(nid);
                if (newCall != null && !newCall.isEmpty()) {
                    normalizedCall = new ArrayList<>();
                    normalizedCall.add(newCall);
                    callFilledFromIndex++;
                    if (!hasCallKey) callFilledFromIndexWhenCallWasMissing++;
                    else callFilledFromIndexWhenCallWasPresent++;
                } else {
                    // queda vacio, pero ya normalizado a []
                    normalizedCall = new ArrayList<>();
                }
            }

            rec.put("call", normalizedCall);

            if (isCallEmpty(normalizedCall)) callEmptyFinal++;
        }

        // 5) Guardar
        File outFile = new File(outPath);
        File parent = outFile.getParentFile();
        if (parent != null) parent.mkdirs();

        mapper.writerWithDefaultPrettyPrinter().writeValue(outFile, dataset);

        // Resumen siempre (compacto)
        System.out.println(
                "STATS: registros=" + total +
                        ", dataset_sin_nid=" + datasetMissingNid +
                        ", monitoring_reemplazado=" + monitoringReplaced +
                        ", monitoring_sin_match=" + monitoringMissingIndex +
                        ", call_rellenado_desde_index=" + callFilledFromIndex +
                        ", call_objeto_a_array=" + callObjectConvertedToArray +
                        ", call_vacio_entrada=" + callEmptyInput +
                        ", call_vacio_salida=" + callEmptyFinal +
                        ", call_presente=" + callPresent +
                        ", call_ausente=" + callMissing +
                        ", call_ausente_rellenado_desde_index=" + callFilledFromIndexWhenCallWasMissing +
                        ", index_registros=" + callIndex.indexTotal +
                        ", index_convocatoria_vacia=" + callIndex.indexConvocatoriaMissingOrEmptyList
        );

        if (debug) {
            System.out.println("DEBUG_INDEX: index_sin_nid = " + callIndex.indexMissingNid);
            System.out.println("DEBUG_INDEX: convocatoria_no_lista = " + callIndex.indexConvocatoriaNotList);
            System.out.println("DEBUG_INDEX: convocatoria_con_items = " + callIndex.indexConvocatoriaHasSomeItems);
            System.out.println("DEBUG_INDEX: convocatoria_sin_item_valido = " + callIndex.indexConvocatoriaNoValidItem);
            System.out.println("DEBUG_INDEX: convocatoria_con_item_valido = " + callIndex.indexConvocatoriaHasValidItem);
            System.out.println("DEBUG_INDEX: call_generable = " + callIndex.indexCallBuildable);

            System.out.println("DEBUG_DATASET: call_presente = " + callPresent);
            System.out.println("DEBUG_DATASET: call_ausente = " + callMissing);
            System.out.println("DEBUG_DATASET: call_ausente_rellenado_desde_index = " + callFilledFromIndexWhenCallWasMissing);
            System.out.println("DEBUG_DATASET: call_presente_vacio_rellenado_desde_index = " + callFilledFromIndexWhenCallWasPresent);
            System.out.println("DEBUG_DATASET: call_null = " + callNull);
            System.out.println("DEBUG_DATASET: call_tipo_objeto = " + callWasObject);
            System.out.println("DEBUG_DATASET: call_tipo_array = " + callWasArray);
            System.out.println("DEBUG_DATASET: call_tipo_inesperado = " + callInvalidType);
            System.out.println("DEBUG_DATASET: call_array_saneado = " + callArraySanitized);
        }

        System.out.println("OK. Generado: " + outPath);
    }

    // ----------------------------
    // Construccion monitoring desde index_con_nid
    // ----------------------------
    private static Map<String, List<Map<String, Object>>> buildMonitoringIndex(
            Map<String, Map<String, Object>> indexRoot
    ) {
        Map<String, List<Map<String, Object>>> out = new HashMap<>();

        for (Map.Entry<String, Map<String, Object>> e : indexRoot.entrySet()) {
            Map<String, Object> obj = e.getValue();
            if (obj == null) continue;

            String nid = asString(obj.get("nid"));
            if (nid == null) continue;
            nid = nid.trim();

            List<Map<String, Object>> monitoring = new ArrayList<>();

            addFromSection(monitoring, obj.get("convocatoria"), "convocatoria");
            addFromSection(monitoring, obj.get("cuestionarios_plantillas"), "cuestionarios_plantillas");
            addFromSection(monitoring, obj.get("seguimiento"), "seguimiento");

            // Opcional: dedupe por (title + uri)
            monitoring = dedupeMonitoring(monitoring);

            out.put(nid, monitoring);
        }

        return out;
    }

    // ----------------------------
    // Construccion call desde convocatoria (index)
    // ----------------------------
    private static CallIndexBuildResult buildCallIndex(Map<String, Map<String, Object>> indexRoot) {
        CallIndexBuildResult res = new CallIndexBuildResult();

        for (Map.Entry<String, Map<String, Object>> e : indexRoot.entrySet()) {
            res.indexTotal++;

            Map<String, Object> obj = e.getValue();
            if (obj == null) {
                // no hay forma de inspeccionar convocatoria ni nid
                res.indexConvocatoriaMissingOrEmptyList++;
                res.indexMissingNid++;
                continue;
            }

            // 1) Stats de convocatoria (independiente de que tenga nid o no)
            Object convObj = obj.get("convocatoria");
            List<?> convList = null;
            boolean convMissingOrEmpty = false;

            if (convObj == null) {
                convMissingOrEmpty = true;
            } else if (!(convObj instanceof List<?>)) {
                res.indexConvocatoriaNotList++;
            } else {
                convList = (List<?>) convObj;
                if (convList.isEmpty()) {
                    convMissingOrEmpty = true;
                } else {
                    res.indexConvocatoriaHasSomeItems++;
                }
            }

            if (convMissingOrEmpty) {
                res.indexConvocatoriaMissingOrEmptyList++;
            }

            // 2) Para construir nid->call necesitamos nid + convocatoria usable
            String nid = asString(obj.get("nid"));
            if (nid == null) {
                res.indexMissingNid++;
                continue;
            }
            nid = nid.trim();

            if (convList == null || convList.isEmpty()) {
                continue;
            }

            Map<String, Object> chosen = chooseConvocatoriaItem(convList);
            if (chosen == null) {
                res.indexConvocatoriaNoValidItem++;
                continue;
            }

            res.indexConvocatoriaHasValidItem++;

            Map<String, Object> call = createCallFromIndexObject(obj, chosen);
            if (call != null && !call.isEmpty()) {
                res.nidToCall.put(nid, call);
                res.indexCallBuildable++;
            }
        }

        return res;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> chooseConvocatoriaItem(List<?> list) {
        // 1) Prioriza name == "CONVOCATORIA" con url
        for (Object itemObj : list) {
            if (!(itemObj instanceof Map<?, ?> raw)) continue;
            Map<String, Object> item = (Map<String, Object>) raw;
            String name = asString(item.get("name"));
            String url = asString(item.get("url"));
            if (isBlank(url)) continue;
            if (name != null && name.trim().equalsIgnoreCase("CONVOCATORIA")) return item;
        }

        // 2) Si no, el primer item con url
        for (Object itemObj : list) {
            if (!(itemObj instanceof Map<?, ?> raw)) continue;
            Map<String, Object> item = (Map<String, Object>) raw;
            String url = asString(item.get("url"));
            if (!isBlank(url)) return item;
        }

        return null;
    }

    private static Map<String, Object> createCallFromIndexObject(Map<String, Object> indexObj, Map<String, Object> convocatoriaItem) {
        String name = asString(convocatoriaItem.get("name"));
        String url = asString(convocatoriaItem.get("url"));
        if (isBlank(url)) return null; // sin uri no tiene sentido

        // Usando "cuerpo" (preferente), con fallback a "especialidad"
        String cuerpo = asString(indexObj.get("cuerpo"));
        if (isBlank(cuerpo)) cuerpo = asString(indexObj.get("especialidad"));

        String title;
        if (!isBlank(name) && !isBlank(cuerpo)) title = name.trim() + " - " + cuerpo.trim();
        else if (!isBlank(name)) title = name.trim();
        else if (!isBlank(cuerpo)) title = cuerpo.trim();
        else title = null;

        Map<String, Object> call = new LinkedHashMap<>();
        if (!isBlank(title)) call.put("title", title);
        call.put("uri", url);
        return call;
    }

    // ----------------------------
    // Normalizacion call
    // ----------------------------
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> normalizeCallToList(Object callObj) {
        List<Map<String, Object>> out = new ArrayList<>();

        if (callObj == null) return out;

        if (callObj instanceof Map<?, ?> rawMap) {
            Map<String, Object> m = (Map<String, Object>) rawMap;
            out.add(m);
            return out;
        }

        if (callObj instanceof List<?> rawList) {
            for (Object item : rawList) {
                if (item instanceof Map<?, ?> rm) {
                    out.add((Map<String, Object>) rm);
                }
            }
            return out;
        }

        // Tipo inesperado: lo consideramos "no usable" y lo normalizamos a []
        return out;
    }

    private static boolean isCallEmpty(Object callObj) {
        if (callObj == null) return true;

        if (callObj instanceof Map<?, ?>) {
            @SuppressWarnings("unchecked")
            Map<String, Object> mm = (Map<String, Object>) callObj;
            return isCallMapEmpty(mm);
        }

        if (callObj instanceof List<?> list) {
            if (list.isEmpty()) return true;
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> mm = (Map<String, Object>) m;
                    if (!isCallMapEmpty(mm)) return false;
                }
            }
            return true;
        }

        // Tipo inesperado: lo tratamos como vacio (lo normalizaremos a [] y, si aplica, se rellenara desde el index)
        return true;
    }

    private static boolean isCallMapEmpty(Map<String, Object> mm) {
        if (mm == null || mm.isEmpty()) return true;
        String title = asString(mm.get("title"));
        String uri = asString(mm.get("uri"));
        return isBlank(title) && isBlank(uri);
    }

    // ----------------------------
    // Monitoring helpers
    // ----------------------------
    @SuppressWarnings("unchecked")
    private static void addFromSection(List<Map<String, Object>> monitoring, Object listObj, String source) {
        if (!(listObj instanceof List<?> list)) return;

        for (Object itemObj : list) {
            if (!(itemObj instanceof Map<?, ?> raw)) continue;
            Map<String, Object> item = (Map<String, Object>) raw;

            String name = asString(item.get("name"));
            String url = asString(item.get("url"));

            if (isBlank(name) && isBlank(url)) continue;

            Map<String, Object> monItem = new LinkedHashMap<>();
            monItem.put("title", name);
            monItem.put("questionnaire", null); // no existe en index, lo dejamos null
            monItem.put("source", source);

            if (!isBlank(url)) {
                Map<String, Object> fld = new LinkedHashMap<>();
                fld.put("uri", url);
                monItem.put("field_link_doc_url", fld);
            }

            monitoring.add(monItem);
        }
    }

    private static List<Map<String, Object>> dedupeMonitoring(List<Map<String, Object>> in) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        List<Map<String, Object>> out = new ArrayList<>();

        for (Map<String, Object> m : in) {
            String title = asString(m.get("title"));
            String uri = null;
            Object fld = m.get("field_link_doc_url");
            if (fld instanceof Map<?, ?> fm) {
                @SuppressWarnings("unchecked")
                Map<String, Object> fmm = (Map<String, Object>) fm;
                uri = asString(fmm.get("uri"));
            }
            String key = (title == null ? "" : title.trim()) + "||" + (uri == null ? "" : uri.trim());
            if (seen.add(key)) out.add(m);
        }

        return out;
    }

    // ----------------------------
    // Helpers
    // ----------------------------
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

    private static String asString(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o);
        return "null".equalsIgnoreCase(s) ? null : s;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
