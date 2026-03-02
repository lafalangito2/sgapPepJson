package pepjson;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.File;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * t9_Ws45AnexarInfo (v4)
 *
 * Args (positional, required):
 *   1) dst_in.json                -> json al que anexar la info (entrada)
 *   2) src_in.json                -> json del que cogemos la info (entrada)
 *   3) dst_out.json               -> json con la info anexada (salida)
 *   4) src_out_annotated.json     -> json de origen ANOTADO: incluye todos los elementos del origen,
 *                                    y para los que hacen match añade el campo "match" con el nid del destino
 *                                    (salida)
 *
 * Optional:
 *   --debug <debug.json>          -> reporte detallado
 *
 * MATCH TOTAL POR:
 *   - cuerpo (campo "cuerpo" o taxo field_taxo_cuerpo)
 *   - especialidad (campo "especialidad" o taxo field_taxo_especialidad)
 *   - vacantes (n_vacancies_total o equivalentes)
 *   - oeps (canonical signature: unique years, sorted)
 *
 * NO se mergean OEPs nunca.
 *
 * IMPORTANTE: En tus JSON, "monitoring" y "call" son ARRAYS (no objetos con docs),
 * por eso esta version mergea arrays directamente y tambien soporta el formato {docs:[...]} por compatibilidad.
 *
 * Se consideran "consumidos" en origen solo si aportan docs nuevos a monitoring o call.
 */
public class t9_Ws45AnexarInfo {

    private static final int MIN_YEAR = 2016;
    private static final Pattern YEAR_4 = Pattern.compile("(19\\d{2}|20\\d{2})");

    public static void main(String[] args) throws Exception {
        Args a = Args.parse(args);

        ObjectMapper mapper = new ObjectMapper(new JsonFactory().enable(JsonParser.Feature.ALLOW_COMMENTS));

        long t0 = System.currentTimeMillis();

        ArrayNode dst = (ArrayNode) mapper.readTree(new File(a.dstInPath));
        ArrayNode src = (ArrayNode) mapper.readTree(new File(a.srcInPath));

        Stats st = new Stats();
        st.dstInSize = dst.size();
        st.srcInSize = src.size();

        // Index destino por match total
        Map<String, ObjectNode> dstIndex = new HashMap<>();
        Map<String, Integer> dstIndexCollisions = new HashMap<>();

        for (JsonNode n : dst) {
            if (!(n instanceof ObjectNode)) {
                st.dstNonObjects++;
                continue;
            }
            ObjectNode o = (ObjectNode) n;
            String key = buildMatchKey(o);

            if (dstIndex.containsKey(key)) {
                dstIndexCollisions.merge(key, 1, Integer::sum);
            } else {
                dstIndex.put(key, o);
            }
        }

        st.dstIndexSize = dstIndex.size();
        st.dstIndexCollisionKeys = dstIndexCollisions.size();

        // Salida anotada del ORIGEN: contiene TODOS los elementos del origen,
        // y para los que hagan match incluye el atributo "match" = <nid_destino>
        // justo despues de "nid".
        ArrayNode srcOutAnnotated = mapper.createArrayNode();
        Report report = new Report();

        // Process source
        for (JsonNode n : src) {
            if (!(n instanceof ObjectNode)) {
                st.srcNonObjects++;
                srcOutAnnotated.add(n);
                continue;
            }
            ObjectNode srcObj = (ObjectNode) n;
            String key = buildMatchKey(srcObj);

            ObjectNode dstMatch = null;
            String matchedKeyUsed = key;

            // Regla obligatoria #1 (prioritaria):
            //   Si en origen la OEP es exactamente ["2023"], entonces intentar PRIMERO match
            //   con destino cuya firma canonical de OEP sea [2022, 2023] (ordenada y unica),
            //   manteniendo cuerpo/especialidad/vacantes y TAMBIEN access/parent.access.
            if (isExactlySingleOepYear(srcObj, 2023)) {
                MatchAttempt first2023 = tryMatchOep2023To2022And2023(srcObj, dstIndex);
                if (first2023 != null) {
                    dstMatch = first2023.dst;
                    matchedKeyUsed = first2023.keyUsed;
                    st.matchRuleOep2023To2022And2023++;
                }
            }

            // 1st attempt (match total por firma OEP exacta)
            if (dstMatch == null) {
                dstMatch = dstIndex.get(key);
                matchedKeyUsed = key;
            }

            // Regla obligatoria #2:
            //   Si en origen la firma OEP canonical es exactamente [2019, 2020, 2021],
            //   entonces intentar primero el match exacto (ya hecho arriba) y DESPUES
            //   intentar match con firma [2019, 2021] (eliminando 2020), manteniendo
            //   cuerpo/especialidad/vacantes y TAMBIEN access/parent.access.
            if (dstMatch == null && isExactlyOepSet(srcObj, setOfInts(2019, 2020, 2021))) {
                MatchAttempt rule2021 = tryMatchOepSetOverride(srcObj, dstIndex, setOfInts(2019, 2021));
                if (rule2021 != null) {
                    dstMatch = rule2021.dst;
                    matchedKeyUsed = rule2021.keyUsed;
                    st.matchRuleOep2019_2020_2021To2019_2021++;
                }
            }

            // Regla obligatoria #3 (similar a la anterior, mismo comportamiento):
            //   Si en origen la firma OEP canonical es exactamente [2019, 2020, 2021],
            //   y NO ha habido match ni exacto ni por la regla #2,
            //   entonces intentar match con firma [2020, 2021] (eliminando 2019), manteniendo
            //   cuerpo/especialidad/vacantes y TAMBIEN access/parent.access.
            if (dstMatch == null && isExactlyOepSet(srcObj, setOfInts(2019, 2020, 2021))) {
                MatchAttempt rule2021b = tryMatchOepSetOverride(srcObj, dstIndex, setOfInts(2020, 2021));
                if (rule2021b != null) {
                    dstMatch = rule2021b.dst;
                    matchedKeyUsed = rule2021b.keyUsed;
                    st.matchRuleOep2019_2020_2021To2020_2021++;
                }
            }

            // 2nd attempt (relax): if source has multiple OEPs, retry matching
            // using each single OEP (keeping cuerpo/especialidad/vacantes y access/parent.access).

            if (dstMatch == null) {
                MatchAttempt relax = tryMatchBySingleOep(srcObj, dstIndex);
                if (relax != null) {
                    dstMatch = relax.dst;
                    matchedKeyUsed = relax.keyUsed;
                    st.matchRelaxSingleOep++;
                }
            }

            if (dstMatch == null) {
                st.noMatch++;
                // sin match -> se vuelca tal cual (sin "match")
                srcOutAnnotated.add(srcObj);
                if (a.debugPath != null) report.noMatch.add(describe(srcObj, "NO_MATCH_TOTAL", key));
                continue;
            }

            st.matchTotal++;

            // Marcas de match (siempre que haya match, haya o no docs nuevos)
            //  - En el objeto de ORIGEN:  match = <nid_destino> (justo despues de nid)
            //  - En el objeto de DESTINO: match = <nid_origen>  (justo despues de nid)
            String srcNid = text(srcObj.get("nid"));
            String dstNid = text(dstMatch.get("nid"));

            // En ORIGEN guardamos el nid del destino con el que se ha hecho match
            putAfterField(mapper, srcObj, "nid", "match", dstNid.isBlank() ? "1" : dstNid);

            // En DESTINO guardamos el nid del origen que ha hecho match
            if (!srcNid.isBlank()) {
                putAfterField(mapper, dstMatch, "nid", "match", srcNid);
            } else {
                // si no hay nid en origen, al menos marcamos el destino como matcheado
                putAfterField(mapper, dstMatch, "nid", "match", "1");
            }

            int addMon = mergeDocsArrayOrDocsObject(mapper, srcObj, dstMatch, "monitoring", report.monitoringDocsAdded, st);
            int addCall = mergeDocsArrayOrDocsObject(mapper, srcObj, dstMatch, "call", report.callDocsAdded, st);

            if (addMon > 0 || addCall > 0) {
                st.matchedAndChanged++;
                st.srcConsumed++;
                if (a.debugPath != null) {
                    report.merged.add(describe(dstMatch,
                            "MERGED (monitoring+=" + addMon + ", call+=" + addCall + ")", matchedKeyUsed));
                }
                // OJO: aunque se considere "consumido" para estadisticas, SIEMPRE lo volcamos en el
                // origen anotado para trazabilidad (con su campo "match").
                srcOutAnnotated.add(srcObj);
            } else {
                st.matchButNoChanges++;
                srcOutAnnotated.add(srcObj);
                if (a.debugPath != null) {
                    report.matchButNoChanges.add(describe(srcObj, "MATCH_BUT_NO_NEW_DOCS_KEPT_IN_REMAINING", matchedKeyUsed));
                }
            }
        }

        st.dstOutSize = dst.size();
        st.srcRemainingSize = srcRemaining.size();

        // Escribir salidas
        mapper.writerWithDefaultPrettyPrinter().writeValue(new File(a.dstOutPath), dst);
        mapper.writerWithDefaultPrettyPrinter().writeValue(new File(a.srcRemainingOutPath), srcOutAnnotated);

        long t1 = System.currentTimeMillis();
        st.elapsedMs = (t1 - t0);

        // Debug opcional
        if (a.debugPath != null) {
            ObjectNode dbg = mapper.createObjectNode();
            dbg.put("dst_in", a.dstInPath);
            dbg.put("src_in", a.srcInPath);
            dbg.put("dst_out", a.dstOutPath);
            dbg.put("src_remaining_out", a.srcRemainingOutPath);

            dbg.put("dst_in_size", st.dstInSize);
            dbg.put("src_in_size", st.srcInSize);
            dbg.put("dst_out_size", st.dstOutSize);
            dbg.put("src_remaining_size", st.srcRemainingSize);

            dbg.put("dst_nonObjects", st.dstNonObjects);
            dbg.put("src_nonObjects", st.srcNonObjects);

            dbg.put("dst_index_size", st.dstIndexSize);
            dbg.put("dst_index_collision_keys", st.dstIndexCollisionKeys);

            dbg.put("match_total", st.matchTotal);
            dbg.put("match_relax_single_oep", st.matchRelaxSingleOep);
            dbg.put("match_rule_oep2023_to_2022_and_2023", st.matchRuleOep2023To2022And2023);
            dbg.put("match_rule_oep2019_2020_2021_to_2019_2021", st.matchRuleOep2019_2020_2021To2019_2021);
            dbg.put("match_rule_oep2019_2020_2021_to_2020_2021", st.matchRuleOep2019_2020_2021To2020_2021);
            dbg.put("no_match", st.noMatch);
            dbg.put("match_but_no_changes", st.matchButNoChanges);
            dbg.put("matched_and_changed", st.matchedAndChanged);
            dbg.put("src_consumed_removed", st.srcConsumed);

            dbg.put("monitoring_docs_added_total", st.monitoringDocsAddedTotal);
            dbg.put("call_docs_added_total", st.callDocsAddedTotal);

            dbg.put("monitoring_nodes_created", st.monitoringNodesCreated);
            dbg.put("call_nodes_created", st.callNodesCreated);

            dbg.put("elapsed_ms", st.elapsedMs);

            dbg.set("merged", mapper.valueToTree(report.merged));
            dbg.set("noMatch", mapper.valueToTree(report.noMatch));
            dbg.set("matchButNoChanges", mapper.valueToTree(report.matchButNoChanges));
            dbg.set("monitoringDocsAdded", mapper.valueToTree(report.monitoringDocsAdded));
            dbg.set("callDocsAdded", mapper.valueToTree(report.callDocsAdded));

            // dst index collisions (first 200)
            ArrayNode col = mapper.createArrayNode();
            int c = 0;
            for (Map.Entry<String, Integer> e : dstIndexCollisions.entrySet()) {
                ObjectNode x = mapper.createObjectNode();
                x.put("matchKey", e.getKey());
                x.put("extraOccurrences", e.getValue());
                col.add(x);
                if (++c >= 200) break;
            }
            dbg.set("dst_index_collisions_sample", col);

            mapper.writerWithDefaultPrettyPrinter().writeValue(new File(a.debugPath), dbg);
        }

        printStats(st, a);
    }

    // ===================== STATS PRINT =====================

    private static void printStats(Stats st, Args a) {
        System.out.println("=== t9_Ws45AnexarInfo STATS ===");
        System.out.println("dst_in:  " + a.dstInPath);
        System.out.println("src_in:  " + a.srcInPath);
        System.out.println("dst_out: " + a.dstOutPath);
        System.out.println("src_remaining_out: " + a.srcRemainingOutPath);
        if (a.debugPath != null) System.out.println("debug:   " + a.debugPath);
        System.out.println();

        System.out.println("Sizes:");
        System.out.println("  dst_in_size           = " + st.dstInSize);
        System.out.println("  src_in_size           = " + st.srcInSize);
        System.out.println("  dst_out_size          = " + st.dstOutSize);
        System.out.println("  src_remaining_size    = " + st.srcRemainingSize);
        System.out.println();

        System.out.println("Non-object entries:");
        System.out.println("  dst_nonObjects        = " + st.dstNonObjects);
        System.out.println("  src_nonObjects        = " + st.srcNonObjects);
        System.out.println();

        System.out.println("Destination index:");
        System.out.println("  dst_index_size        = " + st.dstIndexSize);
        System.out.println("  collision_key_count   = " + st.dstIndexCollisionKeys);
        System.out.println("    (collisions mean multiple dst entries share same match key; only first is used)");
        System.out.println();

        System.out.println("Matching:");
        System.out.println("  match_total           = " + st.matchTotal);
        System.out.println("  match_relax_single_oep= " + st.matchRelaxSingleOep);
        System.out.println("  match_rule_oep2023_to_2022_and_2023   = " + st.matchRuleOep2023To2022And2023);
        System.out.println("  match_rule_oep2019_2020_2021_to_2019_2021 = " + st.matchRuleOep2019_2020_2021To2019_2021);
        System.out.println("  match_rule_oep2019_2020_2021_to_2020_2021 = " + st.matchRuleOep2019_2020_2021To2020_2021);
        System.out.println("  no_match              = " + st.noMatch);
        System.out.println("  match_but_no_changes  = " + st.matchButNoChanges);
        System.out.println("  matched_and_changed   = " + st.matchedAndChanged);
        System.out.println("  src_consumed_removed  = " + st.srcConsumed);
        System.out.println();

        // Requisito: salida por consola del total de elementos con match
        System.out.println("TOTAL_ELEMENTS_WITH_MATCH = " + st.matchTotal);
        System.out.println();

        System.out.println("Docs merge:");
        System.out.println("  monitoring_docs_added_total = " + st.monitoringDocsAddedTotal);
        System.out.println("  call_docs_added_total       = " + st.callDocsAddedTotal);
        System.out.println("  monitoring_nodes_created    = " + st.monitoringNodesCreated);
        System.out.println("  call_nodes_created          = " + st.callNodesCreated);
        System.out.println();

        System.out.println("Time:");
        System.out.println("  elapsed_ms            = " + st.elapsedMs);
        System.out.println("==============================");
    }

    // ===================== MATCH KEY =====================

    private static String buildMatchKey(ObjectNode o) {
        return buildMatchKey(o, null);
    }

    /**
     * Allows overriding the OEP signature (for relax matching) while keeping cuerpo/esp/vac.
     * If overrideOepYears == null, uses the object's own canonical signature.
     */
    private static String buildMatchKey(ObjectNode o, Set<Integer> overrideOepYears) {
        String cuerpo = firstNonEmpty(
                text(o.get("cuerpo")),
                getTaxoValue(o, "field_taxo_cuerpo", "cuerpo")
        );

        String esp = firstNonEmpty(
                text(o.get("especialidad")),
                getTaxoValue(o, "field_taxo_especialidad", "especialidad")
        );

        String vac = getVacancies(o);
        String accSig = buildAccessSignature(o);
        String oepSig = (overrideOepYears == null)
                ? buildOepSignature(o, MIN_YEAR)
                : buildOepSignatureFromYears(overrideOepYears);

        return "cuerpo=" + norm(cuerpo)
                + "|esp=" + norm(esp)
                + "|vac=" + norm(vac)
                + "|acc=" + norm(accSig)
                + "|" + oepSig;
    }



    /**
     * Canonical signature for access matching.
     * Requirement: destination and source must have the same:
     *   - access (string)
     *   - parent[].access (set of strings, sorted)
     *
     * Example:
     *   parent:[{access:"Libre"}], access:"Ordinaria"  ->  parent=[Libre]|access=Ordinaria
     */
    private static String buildAccessSignature(ObjectNode o) {
        String access = text(o.get("access"));

        // parent can be an array of objects, each with "access"
        Set<String> parentAccess = new HashSet<>();
        JsonNode parent = o.get("parent");
        if (parent != null && parent.isArray()) {
            for (JsonNode p : parent) {
                if (p != null && p.isObject()) {
                    String pa = text(p.get("access"));
                    if (pa != null && !pa.isBlank()) parentAccess.add(pa.trim());
                }
            }
        }

        List<String> pal = new ArrayList<>(parentAccess);
        pal.sort(String::compareToIgnoreCase);

        String parentSig = pal.isEmpty() ? "[]" : pal.toString();
        return "parent=" + parentSig + "|access=" + (access == null ? "" : access.trim());
    }

    private static String firstNonEmpty(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return b == null ? "" : b;
    }

    private static Set<Integer> setOfInts(int... years) {
        Set<Integer> s = new HashSet<>();
        for (int y : years) s.add(y);
        return s;
    }


private static boolean isExactlySingleOepYear(ObjectNode o, int year) {
    Set<Integer> years = extractOepYears(o, MIN_YEAR);
    return years.size() == 1 && years.contains(year);
}

    private static boolean isExactlyOepSet(ObjectNode o, Set<Integer> expected) {
        Set<Integer> years = extractOepYears(o, MIN_YEAR);
        return years.equals(expected);
    }

    private static String buildOepSignature(ObjectNode o, int minYear) {
        Set<Integer> years = extractOepYears(o, minYear);
        return buildOepSignatureFromYears(years);
    }

    private static String buildOepSignatureFromYears(Collection<Integer> years) {
        if (years == null || years.isEmpty()) return "OEP:EMPTY";
        // canonical signature: unique years, sorted
        Set<Integer> uniq = new HashSet<>(years);
        List<Integer> list = new ArrayList<>(uniq);
        Collections.sort(list);
        return "OEP:" + list.toString();
    }

    /**
     * If src has multiple OEPs, tries matching against dstIndex by replacing the OEP
     * signature with each single OEP (keeping cuerpo/esp/vac). Newest year first.
     */
    private static MatchAttempt tryMatchBySingleOep(ObjectNode srcObj, Map<String, ObjectNode> dstIndex) {
        Set<Integer> years = extractOepYears(srcObj, MIN_YEAR);
        if (years.size() <= 1) return null;

        List<Integer> ordered = new ArrayList<>(years);
        ordered.sort(Collections.reverseOrder());

        for (Integer y : ordered) {
            String k = buildMatchKey(srcObj, Collections.singleton(y));
            ObjectNode dst = dstIndex.get(k);
            if (dst != null) return new MatchAttempt(dst, k);
        }
        return null;
    }

    /**
     * Regla obligatoria #1:
     *  - Si src tiene exactamente una OEP y es 2023, probar match con la firma {2022, 2023}
     *    (manteniendo cuerpo/esp/vac). Solo aplica si 2022 >= MIN_YEAR.
     */
    private static MatchAttempt tryMatchOep2023To2022And2023(ObjectNode srcObj, Map<String, ObjectNode> dstIndex) {
        Set<Integer> years = extractOepYears(srcObj, MIN_YEAR);
        if (years.size() != 1) return null;
        if (!years.contains(2023)) return null;

        if (2022 < MIN_YEAR) return null;

        Set<Integer> combo = new HashSet<>();
        combo.add(2023);
        combo.add(2022);

        String k = buildMatchKey(srcObj, combo);
        ObjectNode dst = dstIndex.get(k);
        if (dst != null) return new MatchAttempt(dst, k);
        return null;
    }

    private static MatchAttempt tryMatchOepSetOverride(ObjectNode srcObj,
                                                       Map<String, ObjectNode> dstIndex,
                                                       Set<Integer> overrideYears) {
        String k = buildMatchKey(srcObj, overrideYears);
        ObjectNode dst = dstIndex.get(k);
        if (dst != null) return new MatchAttempt(dst, k);
        return null;
    }

    /**
     * Inserta/actualiza un campo justo despues de otro (por orden de serializacion).
     * Jackson suele preservar el orden de insercion en ObjectNode.
     */
    private static void putAfterField(ObjectMapper mapper,
                                      ObjectNode target,
                                      String afterField,
                                      String fieldName,
                                      String value) {
        if (target == null) return;

        // Rebuild to control field order
        ObjectNode rebuilt = mapper.createObjectNode();
        boolean inserted = false;

        // Remove existing field first (to avoid duplicates)
        JsonNode existing = target.get(fieldName);
        if (existing != null) target.remove(fieldName);

        Iterator<Map.Entry<String, JsonNode>> it = target.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            rebuilt.set(e.getKey(), e.getValue());

            if (!inserted && e.getKey().equals(afterField)) {
                rebuilt.put(fieldName, value);
                inserted = true;
            }
        }

        if (!inserted) {
            rebuilt.put(fieldName, value);
        }

        target.removeAll();
        target.setAll(rebuilt);
    }

    private static Set<Integer> extractOepYears(ObjectNode o, int minYear) {
        Set<Integer> years = new HashSet<>();
        ArrayNode arr = asArray(o.get("field_taxo_oep"));
        if (arr == null) return years;

        for (JsonNode it : arr) {
            String s = text(it.get("oep"));
            Integer y = extractYear(s);
            if (y == null) continue;
            if (y < minYear) continue;
            years.add(y);
        }
        return years;
    }

    private static Integer extractYear(String s) {
        if (s == null) return null;
        Matcher m = YEAR_4.matcher(s);
        if (!m.find()) return null;
        try {
            return Integer.parseInt(m.group(1));
        } catch (Exception e) {
            return null;
        }
    }

    // ===================== MERGE DOCS =====================

    /**
     * Soporta:
     *  - nodeName: [ {...doc...}, {...} ]                (tu caso real)
     *  - nodeName: { "docs": [ {...}, {...} ] }          (compatibilidad)
     */
    private static int mergeDocsArrayOrDocsObject(ObjectMapper mapper,
                                                 ObjectNode src,
                                                 ObjectNode dst,
                                                 String nodeName,
                                                 List<String> reportSink,
                                                 Stats st) {

        JsonNode srcNode = src.get(nodeName);
        if (srcNode == null || srcNode.isNull()) return 0;

        ArrayNode srcDocs = extractDocsArray(srcNode);
        if (srcDocs == null || srcDocs.size() == 0) return 0;

        JsonNode dstNode = dst.get(nodeName);
        if (dstNode == null || dstNode.isNull()) {
            // copiar tal cual el formato del origen
            dst.set(nodeName, srcNode.deepCopy());
            int added = srcDocs.size();
            reportSink.add(nodeName + " created for nid=" + text(dst.get("nid")) + " added=" + added);
            if ("monitoring".equals(nodeName)) { st.monitoringNodesCreated++; st.monitoringDocsAddedTotal += added; }
            if ("call".equals(nodeName)) { st.callNodesCreated++; st.callDocsAddedTotal += added; }
            return added;
        }

        ArrayNode dstDocs = extractDocsArray(dstNode);
        if (dstDocs == null) {
            // destino tiene formato inesperado; lo reemplazamos por el del origen (seguro)
            dst.set(nodeName, srcNode.deepCopy());
            int added = srcDocs.size();
            reportSink.add(nodeName + " replaced (unexpected format) nid=" + text(dst.get("nid")) + " added=" + added);
            if ("monitoring".equals(nodeName)) st.monitoringDocsAddedTotal += added;
            if ("call".equals(nodeName)) st.callDocsAddedTotal += added;
            return added;
        }

        Set<String> seen = new HashSet<>();
        for (JsonNode d : dstDocs) {
            String k = docKey(d);
            if (!k.isEmpty()) seen.add(k);
        }

        int added = 0;
        for (JsonNode d : srcDocs) {
            String k = docKey(d);
            if (k.isEmpty() || seen.contains(k)) continue;
            dstDocs.add(d.deepCopy());
            seen.add(k);
            added++;
        }

        if (added > 0) {
            reportSink.add(nodeName + " nid=" + text(dst.get("nid")) + " added=" + added);
            if ("monitoring".equals(nodeName)) st.monitoringDocsAddedTotal += added;
            if ("call".equals(nodeName)) st.callDocsAddedTotal += added;
        }
        return added;
    }

    private static ArrayNode extractDocsArray(JsonNode node) {
        if (node instanceof ArrayNode) return (ArrayNode) node;
        if (node instanceof ObjectNode) {
            JsonNode docs = ((ObjectNode) node).get("docs");
            if (docs instanceof ArrayNode) return (ArrayNode) docs;
        }
        return null;
    }

    private static String docKey(JsonNode doc) {
        if (doc == null || doc.isNull()) return "";
        String url = text(doc.get("url"));
        if (!url.isEmpty()) return "url:" + url;

        String title = text(doc.get("title"));
        String date = text(doc.get("date"));
        String src = text(doc.get("src"));
        return "t:" + title + "|d:" + date + "|s:" + src;
    }

    // ===================== FIELD EXTRACTORS =====================

    private static String getTaxoValue(ObjectNode o, String fieldName, String keyInside) {
        JsonNode n = o.get(fieldName);
        if (n == null || n.isNull()) return "";

        if (n.isTextual()) return n.asText("");

        if (n instanceof ObjectNode) {
            return text(((ObjectNode) n).get(keyInside));
        }

        if (n instanceof ArrayNode) {
            ArrayNode arr = (ArrayNode) n;
            if (arr.size() == 0) return "";
            JsonNode first = arr.get(0);
            if (first == null || first.isNull()) return "";
            if (first.isTextual()) return first.asText("");
            if (first instanceof ObjectNode) return text(((ObjectNode) first).get(keyInside));
        }

        return "";
    }

    private static String getVacancies(ObjectNode o) {
        // in your files it's n_vacancies_total
        String[] keys = {
                "n_vacancies_total",
                "numero_vacantes", "num_vacantes", "vacantes", "vacancies",
                "field_numero_vacantes", "field_num_vacantes", "field_vacancies"
        };

        for (String k : keys) {
            JsonNode n = o.get(k);
            String v = readScalarOrFirst(n);
            if (!v.isEmpty()) return v;
        }

        JsonNode n = o.get("field_taxo_vacancies");
        return readScalarOrFirst(n);
    }

    private static String readScalarOrFirst(JsonNode n) {
        if (n == null || n.isNull()) return "";
        if (n.isNumber()) return n.asText();
        if (n.isTextual()) return n.asText("");

        if (n instanceof ObjectNode) {
            ObjectNode o = (ObjectNode) n;
            String v = text(o.get("value"));
            if (!v.isEmpty()) return v;
            v = text(o.get("vacancies"));
            if (!v.isEmpty()) return v;
            v = text(o.get("plazas"));
            return v;
        }

        if (n instanceof ArrayNode) {
            ArrayNode arr = (ArrayNode) n;
            if (arr.size() == 0) return "";
            JsonNode first = arr.get(0);
            if (first == null || first.isNull()) return "";
            if (first.isNumber() || first.isTextual()) return first.asText("");
            if (first instanceof ObjectNode) {
                ObjectNode o = (ObjectNode) first;
                String v = text(o.get("value"));
                if (!v.isEmpty()) return v;
                v = text(o.get("vacancies"));
                if (!v.isEmpty()) return v;
                v = text(o.get("plazas"));
                return v;
            }
        }
        return "";
    }

    // ===================== JSON HELPERS =====================

    private static String text(JsonNode n) {
        if (n == null || n.isNull()) return "";
        return n.asText("");
    }

    private static String norm(String s) {
        if (s == null) return "";
        return s.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static ArrayNode asArray(JsonNode n) {
        return (n instanceof ArrayNode) ? (ArrayNode) n : null;
    }

    private static String describe(ObjectNode o, String msg, String key) {
        return msg + " nid=" + text(o.get("nid")) + " key=" + key;
    }

    // ===================== ARGS + REPORT + STATS =====================

    private static class Args {
        String dstInPath;
        String srcInPath;
        String dstOutPath;
        String srcRemainingOutPath;
        String debugPath;

        static Args parse(String[] args) {
            List<String> pos = new ArrayList<>();
            Args a = new Args();

            for (int i = 0; i < args.length; i++) {
                if ("--debug".equals(args[i])) {
                    if (i + 1 >= args.length) throw new IllegalArgumentException("Missing value after --debug");
                    a.debugPath = args[++i];
                } else {
                    pos.add(args[i]);
                }
            }

            if (pos.size() != 4) {
                throw new IllegalArgumentException(
                        "Uso: <dst_in.json> <src_in.json> <dst_out.json> <src_remaining_out.json> [--debug debug.json]"
                );
            }

            a.dstInPath = pos.get(0);
            a.srcInPath = pos.get(1);
            a.dstOutPath = pos.get(2);
            a.srcRemainingOutPath = pos.get(3);
            return a;
        }
    }

    private static class Report {
        List<String> merged = new ArrayList<>();
        List<String> noMatch = new ArrayList<>();
        List<String> matchButNoChanges = new ArrayList<>();
        List<String> monitoringDocsAdded = new ArrayList<>();
        List<String> callDocsAdded = new ArrayList<>();
    }

    private static class Stats {
        int dstInSize;
        int srcInSize;
        int dstOutSize;
        int srcRemainingSize;

        int dstNonObjects;
        int srcNonObjects;

        int dstIndexSize;
        int dstIndexCollisionKeys;

        int matchTotal;
        int matchRelaxSingleOep;
        int matchRuleOep2023To2022And2023;
        int matchRuleOep2019_2020_2021To2019_2021;
        int matchRuleOep2019_2020_2021To2020_2021;
        int noMatch;
        int matchButNoChanges;
        int matchedAndChanged;
        int srcConsumed;

        int monitoringDocsAddedTotal;
        int callDocsAddedTotal;

        int monitoringNodesCreated;
        int callNodesCreated;

        long elapsedMs;
    }

    private static class MatchAttempt {
        final ObjectNode dst;
        final String keyUsed;

        MatchAttempt(ObjectNode dst, String keyUsed) {
            this.dst = dst;
            this.keyUsed = keyUsed;
        }
    }
}
