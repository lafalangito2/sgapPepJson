package pepjson;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.util.*;

/**
 * Adds:
 *  - cuerpo, especialidad (after nid)
 *  - tipopersonal (after nid): laboral if staff (deep inside field_taxo_personal tree) == "Personal laboral" else funcionario
 *  - oeps (after nid): string join of field_taxo_oep[*].oep (no dups)
 *
 * Output stats:
 *   ==== FUNCIONARIO ====
 *   Subtotal FUNCIONARIO: N
 *   AGRUPACIÓN por oeps, parentAccess y access.
 *
 *   ==== LABORAL ====
 *   Subtotal LABORAL: N
 *   AGRUPACIÓN por oeps, parentAccess y access.
 */
public class t5_DatasetCuerpoEspecialidadAdder {

    public static void main(String[] rawArgs) throws Exception {
        String[] args = cleanArgs(rawArgs);

        boolean debug = false;
        List<String> positional = new ArrayList<>();
        for (String a : args) {
            if ("--debug".equalsIgnoreCase(a)) debug = true;
            else positional.add(a);
        }

        if (positional.size() < 2) {
            System.err.println("Uso: java t5_DatasetCuerpoEspecialidadAdder [--debug] <input_dataset.json> <output_dataset.json>");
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
        int updated = 0;
        int missingPersonal = 0;
        int missingCuerpo = 0;
        int missingEspecialidad = 0;

        // Stats by tipopersonal
        int subtotalFunc = 0;
        int subtotalLab = 0;

        Map<String, Integer> groupsFunc = new LinkedHashMap<>();
        Map<String, Integer> groupsLab = new LinkedHashMap<>();

        for (int i = 0; i < dataset.size(); i++) {
            Map<String, Object> rec = dataset.get(i);

            PersonalRefs refs = getPersonalRefs(rec);
            if (refs == null) {
                missingPersonal++;
            }

            String cuerpo = (refs == null) ? null : extractCodigo(refs.bodyGroupCategory);
            String especialidad = (refs == null) ? null : extractCodigo(refs.specialty);

            boolean changed = false;

            boolean callChanged = normalizeCallToArray(rec);
            if (callChanged) changed = true;

            if (cuerpo != null) {
                Object prev = rec.get("cuerpo");
                if (!Objects.equals(asString(prev), cuerpo)) {
                    rec.put("cuerpo", cuerpo);
                    changed = true;
                }
            } else {
                if (refs != null) missingCuerpo++;
            }

            if (especialidad != null) {
                Object prev = rec.get("especialidad");
                if (!Objects.equals(asString(prev), especialidad)) {
                    rec.put("especialidad", especialidad);
                    changed = true;
                }
            } else {
                if (refs != null) missingEspecialidad++;
            }

            String tipoPersonal = computeTipoPersonal(rec);
            Object prevTipo = rec.get("tipopersonal");
            if (!Objects.equals(asString(prevTipo), tipoPersonal)) {
                rec.put("tipopersonal", tipoPersonal);
                changed = true;
            }

            String oeps = extractOeps(rec);
            Object prevOeps = rec.get("oeps");
            if (!Objects.equals(asString(prevOeps), oeps)) {
                if (oeps != null) rec.put("oeps", oeps);
                else rec.remove("oeps");
                changed = true;
            }

            Map<String, Object> ordered = reorderAfterNid(rec);
            dataset.set(i, ordered);

            // ---- Stats keys: oeps, parentAccess, access (from field_taxo_acceso)
            AccessInfo accInfo = extractAccessInfo(ordered);
            String oepsKey = (oeps == null || oeps.isBlank()) ? "(sin oeps)" : oeps;
            String parentAccessKey = (accInfo.parentAccess == null || accInfo.parentAccess.isBlank()) ? "(sin parentAccess)" : accInfo.parentAccess;
            String accessKey = (accInfo.access == null || accInfo.access.isBlank()) ? "(sin access)" : accInfo.access;

            String groupKey = oepsKey + " | " + parentAccessKey + " | " + accessKey;

            if ("laboral".equalsIgnoreCase(tipoPersonal)) {
                subtotalLab++;
                groupsLab.put(groupKey, groupsLab.getOrDefault(groupKey, 0) + 1);
            } else {
                subtotalFunc++;
                groupsFunc.put(groupKey, groupsFunc.getOrDefault(groupKey, 0) + 1);
            }

            if (debug) {
                System.out.println("DEBUG nid=" + ordered.get("nid")
                        + " | tipopersonal=" + tipoPersonal
                        + " | staff=" + extractStaffFromFieldTaxoPersonal(ordered)
                        + " | oeps=" + oepsKey
                        + " | parentAccess=" + parentAccessKey
                        + " | access=" + accessKey);
            }

            if (changed) updated++;
        }

        // Save
        File outFile = new File(outPath);
        File parent = outFile.getParentFile();
        if (parent != null) parent.mkdirs();
        mapper.writerWithDefaultPrettyPrinter().writeValue(outFile, dataset);

        if (debug) {
            System.out.println("DEBUG: total entrada = " + total);
            System.out.println("DEBUG: registros con cambios = " + updated);
            System.out.println("DEBUG: sin field_taxo_personal usable = " + missingPersonal);
            System.out.println("DEBUG: sin cuerpo (no extraíble) = " + missingCuerpo);
            System.out.println("DEBUG: sin especialidad (no extraíble) = " + missingEspecialidad);
            System.out.println("DEBUG: total salida = " + dataset.size());
        }

        // ---- Output requested
        System.out.println("TOTAL items JSON: " + total);
        System.out.println();

        printSection("FUNCIONARIO", subtotalFunc, groupsFunc);
        System.out.println();
        printSection("LABORAL", subtotalLab, groupsLab);

        System.out.println();
        System.out.println("OK. Generado: " + outPath);
    }

    private static void printSection(String label, int subtotal, Map<String, Integer> groups) {
        System.out.println("==== " + label + " ====");
        System.out.println("Subtotal " + label + ": " + subtotal);
        System.out.println("AGRUPACIÓN por oeps, parentAccess y access:");

        List<Map.Entry<String, Integer>> entries = new ArrayList<>(groups.entrySet());
        entries.sort((a, b) -> {
            int c = Integer.compare(b.getValue(), a.getValue());
            return (c != 0) ? c : a.getKey().compareToIgnoreCase(b.getKey());
        });

        for (Map.Entry<String, Integer> e : entries) {
            // Human format: "<oeps>, <parentAccess>, <access>, <n> items"
            String[] parts = e.getKey().split("\\s\\|\\s", 3);
            String oeps = parts.length > 0 ? parts[0] : "(sin oeps)";
            String parentAccess = parts.length > 1 ? parts[1] : "(sin parentAccess)";
            String access = parts.length > 2 ? parts[2] : "(sin access)";
            System.out.println(oeps + ", " + parentAccess + ", " + access + ", " + e.getValue() + " items");
        }

        if (entries.isEmpty()) {
            System.out.println("(sin grupos)");
        }
    }

    // ------------------------- cuerpo/especialidad -------------------------

    private static String extractCodigo(String value) {
        if (value == null) return null;

        String t = value.trim();
        if (t.isEmpty() || "null".equalsIgnoreCase(t)) return null;

        if (t.toLowerCase(Locale.ROOT).startsWith("grupo ")) {
            return t.substring(6).trim();
        }

        int idx = t.indexOf(' ');
        return (idx > 0) ? t.substring(0, idx).trim() : t;
    }

    private static PersonalRefs getPersonalRefs(Map<String, Object> rec) {
        if (rec == null) return null;

        Object ftp = rec.get("field_taxo_personal");
        if (!(ftp instanceof List<?> list) || list.isEmpty()) return null;

        Map<String, Object> personal = null;
        for (Object o : list) {
            if (o instanceof Map<?, ?> m) {
                @SuppressWarnings("unchecked")
                Map<String, Object> mm = (Map<String, Object>) m;
                personal = mm;
                break;
            }
        }
        if (personal == null) return null;

        String specialty = asString(personal.get("specialty"));

        String bodyGroupCategory = null;
        Object parentObj = personal.get("parent");
        if (parentObj instanceof List<?> pl && !pl.isEmpty()) {
            for (Object p : pl) {
                if (p instanceof Map<?, ?> pm) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> parentMap = (Map<String, Object>) pm;
                    String bgc = asString(parentMap.get("body_group_category"));
                    if (bgc != null && !bgc.isBlank()) {
                        bodyGroupCategory = bgc;
                        break;
                    }
                }
            }
        } else {
            bodyGroupCategory = asString(personal.get("body_group_category"));
        }

        return new PersonalRefs(bodyGroupCategory, specialty);
    }

    private record PersonalRefs(String bodyGroupCategory, String specialty) {}

    // ------------------------- tipopersonal from staff deep -------------------------

    private static String computeTipoPersonal(Map<String, Object> rec) {
        String staff = extractStaffFromFieldTaxoPersonal(rec);
        if (staff != null && staff.trim().equalsIgnoreCase("Personal laboral")) return "laboral";
        return "funcionario";
    }

    private static String extractStaffFromFieldTaxoPersonal(Map<String, Object> rec) {
        if (rec == null) return null;

        Object ftp = rec.get("field_taxo_personal");
        if (!(ftp instanceof List<?> list) || list.isEmpty()) return null;

        for (Object it : list) {
            String found = findFirstStringByKeyDeep(it, "staff");
            if (found != null && !found.isBlank()) return found;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static String findFirstStringByKeyDeep(Object node, String wantedKey) {
        if (node == null || wantedKey == null) return null;

        if (node instanceof Map<?, ?>) {
            Map<Object, Object> map = (Map<Object, Object>) node;

            if (map.containsKey(wantedKey)) {
                String s = asString(map.get(wantedKey));
                if (s != null && !s.isBlank()) return s;
            }

            if (map.containsKey("parent")) {
                String s = findFirstStringByKeyDeep(map.get("parent"), wantedKey);
                if (s != null) return s;
            }

            for (Object v : map.values()) {
                String s = findFirstStringByKeyDeep(v, wantedKey);
                if (s != null) return s;
            }
        } else if (node instanceof List<?>) {
            for (Object it : (List<Object>) node) {
                String s = findFirstStringByKeyDeep(it, wantedKey);
                if (s != null) return s;
            }
        }

        return null;
    }

    // ------------------------- oeps -------------------------

    private static String extractOeps(Map<String, Object> rec) {
        Object o = rec.get("field_taxo_oep");
        if (!(o instanceof List<?> list) || list.isEmpty()) return null;

        LinkedHashSet<String> vals = new LinkedHashSet<>();
        for (Object it : list) {
            if (!(it instanceof Map<?, ?> m)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> mm = (Map<String, Object>) m;

            String v = asString(mm.get("oep"));
            if (v == null) v = asString(mm.get("name"));
            if (v == null) v = asString(mm.get("title"));

            if (v != null) {
                String t = v.trim();
                if (!t.isEmpty()) vals.add(t);
            }
        }

        if (vals.isEmpty()) return null;
        return String.join(", ", vals);
    }

    // ------------------------- access + parentAccess from field_taxo_acceso -------------------------

    private record AccessInfo(String parentAccess, String access) {}

    /**
     * From structure:
     * field_taxo_acceso: [ { parent: [ { access: "Libre" } ], access: "Estabilización" } ]
     *
     * - access: unique join of each element.access
     * - parentAccess: unique join of each element.parent[*].access
     */
    private static AccessInfo extractAccessInfo(Map<String, Object> rec) {
        if (rec == null) return new AccessInfo(null, null);

        Object fta = rec.get("field_taxo_acceso");
        if (!(fta instanceof List<?> list) || list.isEmpty()) return new AccessInfo(null, null);

        LinkedHashSet<String> accessVals = new LinkedHashSet<>();
        LinkedHashSet<String> parentAccessVals = new LinkedHashSet<>();

        for (Object it : list) {
            if (!(it instanceof Map<?, ?> m)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> mm = (Map<String, Object>) m;

            String access = asString(mm.get("access"));
            if (access != null && !access.isBlank()) accessVals.add(access.trim());

            Object parentObj = mm.get("parent");
            if (parentObj instanceof List<?> parents) {
                for (Object p : parents) {
                    if (p instanceof Map<?, ?> pm) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> pmap = (Map<String, Object>) pm;
                        String pa = asString(pmap.get("access"));
                        if (pa != null && !pa.isBlank()) parentAccessVals.add(pa.trim());
                    }
                }
            }
        }

        String accessJoined = accessVals.isEmpty() ? null : String.join(", ", accessVals);
        String parentAccessJoined = parentAccessVals.isEmpty() ? null : String.join(", ", parentAccessVals);

        return new AccessInfo(parentAccessJoined, accessJoined);
    }

    // ------------------------- key order -------------------------

    private static Map<String, Object> reorderAfterNid(Map<String, Object> rec) {
        LinkedHashMap<String, Object> out = new LinkedHashMap<>();

        Set<String> deferred = Set.of("cuerpo", "especialidad", "tipopersonal", "oeps");

        boolean insertedBlock = false;
        for (Map.Entry<String, Object> e : rec.entrySet()) {
            String k = e.getKey();
            if (deferred.contains(k)) continue;

            out.put(k, e.getValue());

            if (!insertedBlock && "nid".equals(k)) {
                if (rec.containsKey("cuerpo")) out.put("cuerpo", rec.get("cuerpo"));
                if (rec.containsKey("especialidad")) out.put("especialidad", rec.get("especialidad"));
                if (rec.containsKey("tipopersonal")) out.put("tipopersonal", rec.get("tipopersonal"));
                if (rec.containsKey("oeps")) out.put("oeps", rec.get("oeps"));
                insertedBlock = true;
            }
        }

        if (!insertedBlock) {
            LinkedHashMap<String, Object> out2 = new LinkedHashMap<>();
            if (rec.containsKey("cuerpo")) out2.put("cuerpo", rec.get("cuerpo"));
            if (rec.containsKey("especialidad")) out2.put("especialidad", rec.get("especialidad"));
            if (rec.containsKey("tipopersonal")) out2.put("tipopersonal", rec.get("tipopersonal"));
            if (rec.containsKey("oeps")) out2.put("oeps", rec.get("oeps"));
            out2.putAll(out);
            return out2;
        }

        return out;
    }

    // ------------------------- misc -------------------------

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

    @SuppressWarnings("unchecked")
    private static boolean normalizeCallToArray(Map<String, Object> rec) {
        Object callObj = rec.get("call");
        if (callObj == null) return false;

        if (callObj instanceof List<?>) return false;

        if (callObj instanceof Map<?, ?> m) {
            List<Map<String, Object>> arr = new ArrayList<>();
            arr.add((Map<String, Object>) m);
            rec.put("call", arr);
            return true;
        }

        return false;
    }
}
