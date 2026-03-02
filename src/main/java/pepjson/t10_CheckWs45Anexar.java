package pepjson;
import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * t10_CheckWs45Anexar
 *
 * CONTROL/QA del dataset (1 JSON array).
 *
 * Antes: duplicados por Key V3 (sin OEP):
 *   - cuerpo
 *   - especialidad
 *   - accessSig = sort(access, parentAccess).join("|") (orden-independiente)
 *   - n_vacancies_total
 *
 * Ahora: alineado con el MERGE:
 *   - CoreKeyV2 = (cuerpo + especialidad + accessSig + n_vacancies_total)
 *   - OEP disambiguation: oepSig = años extraídos de field_taxo_oep (orden-independiente, distinct)
 *
 * Report JSON automático:
 *   <outDir>/t10_CheckWs45Anexar.report.json
 *
 * Incluye:
 *  - duplicatesAfterMerge_sameChanged / duplicatesAfterMerge_diffChanged (por Key V3 tradicional)
 *  - NUEVO:
 *      duplicatesByCoreKeyV2 (ambigüedad: mismo coreKey con múltiples OEPs)
 *      duplicatesByCoreKeyV2_OepSig_sameChanged / _diffChanged (duplicados reales considerando OEP)
 *      ambiguousCoreKeyV2Groups (coreKey con >1 oepSig)
 *
 *  - arrays de NIDs:
 *      elementsWithoutKeyV3_nids
 *      missingEspecialidad_nids
 *      withoutOepAfterMinFilter_nids
 *
 * Uso:
 *   java t10_CheckWs45Anexar input.json
 *   java t10_CheckWs45Anexar --minOep 2016 input.json
 *   java t10_CheckWs45Anexar --outDir /home/ojr001/desa/pepjson/output input.json
 */
public class t10_CheckWs45Anexar {

    private static final String DEFAULT_OUT_DIR = "/home/ojr001/desa/pepjson/output";
    private static final Pattern YEAR_PATTERN = Pattern.compile("(?<!\\d)(19\\d{2}|20\\d{2})(?!\\d)");

    public static void main(String[] args) throws Exception {
        Instant start = Instant.now();

        Args a = Args.parse(args);

        ObjectMapper mapper = new ObjectMapper();
        mapper.enable(SerializationFeature.INDENT_OUTPUT);
        mapper.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        mapper.configure(JsonGenerator.Feature.ESCAPE_NON_ASCII, false);

        ArrayNode root = readArray(mapper, a.inputFile);

        Stats stats = new Stats(a.inputFile.getAbsolutePath(), a.minOep, root.size());

        // Elementos completos para reporte
        ArrayNode missingOrEmptyOepNodes = mapper.createArrayNode();
        ArrayNode withoutOepAfterFilterNodes = mapper.createArrayNode();
        ArrayNode elementsWithoutKeyNodes = mapper.createArrayNode();

        // NIDs específicos solicitados
        ArrayNode elementsWithoutKeyV3Nids = mapper.createArrayNode();
        ArrayNode missingEspecialidadNids = mapper.createArrayNode();
        ArrayNode withoutOepAfterMinFilterNids = mapper.createArrayNode();

        // Duplicados por Key V3 (legacy)
        Map<String, List<ElementRef>> byKeyV3 = new LinkedHashMap<>();

        // NUEVO: CoreKeyV2 -> lista
        Map<String, List<ElementRef>> byCoreKeyV2 = new LinkedHashMap<>();

        // NUEVO: CoreKeyV2+OepSig -> lista (duplicado real con OEP)
        Map<String, List<ElementRef>> byCoreKeyV2PlusOep = new LinkedHashMap<>();

        for (int i = 0; i < root.size(); i++) {
            JsonNode n = root.get(i);
            if (n == null || !n.isObject()) {
                stats.nonObjectElements++;
                continue;
            }
            ObjectNode obj = (ObjectNode) n;

            String nid = text(obj.get("nid"));
            String changed = text(obj.get("changed"));

            String cuerpo = norm(text(obj.get("cuerpo")));
            String especialidad = norm(text(obj.get("especialidad")));
            String vacancies = normalizeVacancies(text(obj.get("n_vacancies_total")));

            AccessInfo acc = readAccessInfo(obj);
            String accessSig = buildAccessSignature(acc.access, acc.parentAccess);

            OepInfo oeps = readOeps(obj, a.minOep);
            String oepSig = buildOepSignature(obj); // firma de años (orden independiente)

            // Elementos completos para report
            if (oeps.allParsedYearsCount == 0) missingOrEmptyOepNodes.add(obj.deepCopy());
            if (oeps.filteredYearsCount == 0) withoutOepAfterFilterNodes.add(obj.deepCopy());

            // NIDs solicitados
            if (isBlank(especialidad)) {
                missingEspecialidadNids.add(nid == null ? "(null)" : nid);
            }
            if (oeps.filteredYearsCount == 0) {
                withoutOepAfterMinFilterNids.add(nid == null ? "(null)" : nid);
            }

            // Stats faltantes
            if (isBlank(cuerpo)) stats.missingCuerpo++;
            if (isBlank(especialidad)) stats.missingEspecialidad++;
            if (isBlank(vacancies)) stats.missingVacancies++;
            if (isBlank(accessSig)) stats.missingAccessSig++;
            if (oeps.allParsedYearsCount == 0) stats.missingOepArrayOrUnparseable++;
            if (oeps.filteredYearsCount == 0) stats.noOepAfterMinFilter++;

            // Distribuciones
            if (!isBlank(cuerpo)) stats.cuerpoCount.merge(cuerpo, 1, Integer::sum);
            if (!isBlank(especialidad)) stats.especialidadCount.merge(especialidad, 1, Integer::sum);
            if (!isBlank(accessSig)) stats.accessSigCount.merge(accessSig, 1, Integer::sum);
            if (!isBlank(vacancies)) stats.vacanciesCount.merge(vacancies, 1, Integer::sum);

            // OEP stats
            stats.totalOepRawEntries += oeps.rawEntriesCount;
            stats.totalOepParsedYears += oeps.allParsedYearsCount;
            stats.totalOepParsedYearsFiltered += oeps.filteredYearsCount;
            if (oeps.minYearAll != null) stats.minOepOverall = min(stats.minOepOverall, oeps.minYearAll);
            if (oeps.maxYearAll != null) stats.maxOepOverall = max(stats.maxOepOverall, oeps.maxYearAll);

            // Key V3 (legacy)
            String keyV3 = buildKeyV3(cuerpo, especialidad, accessSig, vacancies);

            // CoreKeyV2 (merge actual, sin OEP)
            String coreKeyV2 = buildCoreKeyV2(cuerpo, especialidad, accessSig, vacancies);

            if (keyV3 == null) {
                stats.elementsWithoutKey++;
                elementsWithoutKeyNodes.add(obj.deepCopy());
                elementsWithoutKeyV3Nids.add(nid == null ? "(null)" : nid);
                continue;
            }

            ElementRef ref = new ElementRef(
                    i, nid, changed, cuerpo, especialidad, accessSig, vacancies, oepSig
            );

            byKeyV3.computeIfAbsent(keyV3, k -> new ArrayList<>()).add(ref);

            if (coreKeyV2 != null) {
                byCoreKeyV2.computeIfAbsent(coreKeyV2, k -> new ArrayList<>()).add(ref);
                String corePlusOep = coreKeyV2 + "||oepSig=" + (oepSig == null ? "" : oepSig);
                byCoreKeyV2PlusOep.computeIfAbsent(corePlusOep, k -> new ArrayList<>()).add(ref);
            }
        }

        // ================= Duplicados LEGACY (Key V3) =================
        stats.uniqueKeys = byKeyV3.size();

        List<DuplicateGroup> legacyDuplicateGroups = new ArrayList<>();
        int duplicatedElementsTotal = 0;

        for (Map.Entry<String, List<ElementRef>> e : byKeyV3.entrySet()) {
            List<ElementRef> list = e.getValue();
            if (list.size() > 1) {
                duplicatedElementsTotal += list.size();
                legacyDuplicateGroups.add(new DuplicateGroup(e.getKey(), list));
            }
        }

        stats.duplicateGroups = legacyDuplicateGroups.size();
        stats.duplicatedElements = duplicatedElementsTotal;

        legacyDuplicateGroups.sort((a1, a2) -> Integer.compare(a2.items.size(), a1.items.size()));

        DuplicatesSplit splitLegacy = splitDuplicatesByChanged(legacyDuplicateGroups);

        // ================= NUEVO: Ambigüedad por CoreKeyV2 =================
        CoreDuplicatesReport coreReport = buildCoreDuplicatesReport(byCoreKeyV2, byCoreKeyV2PlusOep);

        stats.elapsedMs = Duration.between(start, Instant.now()).toMillis();

        // Consola
        printConsole(stats, coreReport);

        // Report JSON
        File reportFile = buildDefaultReportFile(a.outDir);
        writeReportJson(
                mapper,
                reportFile,
                stats,
                missingOrEmptyOepNodes,
                withoutOepAfterFilterNodes,
                elementsWithoutKeyNodes,
                elementsWithoutKeyV3Nids,
                missingEspecialidadNids,
                withoutOepAfterMinFilterNids,
                splitLegacy,
                coreReport
        );

        System.out.println("Reporte JSON escrito en        : " + reportFile.getAbsolutePath());
    }

    // -------------------- NUEVO: Reporte coreKey + OEP --------------------

    private static class CoreDuplicatesReport {
        final List<Map<String, Object>> duplicatesByCoreKeyV2; // grupos con size>1 por coreKey
        final List<Map<String, Object>> ambiguousCoreKeyV2Groups; // coreKey con >1 oepSig distinto
        final DuplicatesSplit byCoreKeyV2PlusOepSplit; // duplicados "reales" (coreKey+oepSig)

        CoreDuplicatesReport(List<Map<String, Object>> duplicatesByCoreKeyV2,
                             List<Map<String, Object>> ambiguousCoreKeyV2Groups,
                             DuplicatesSplit byCoreKeyV2PlusOepSplit) {
            this.duplicatesByCoreKeyV2 = duplicatesByCoreKeyV2;
            this.ambiguousCoreKeyV2Groups = ambiguousCoreKeyV2Groups;
            this.byCoreKeyV2PlusOepSplit = byCoreKeyV2PlusOepSplit;
        }
    }

    private static CoreDuplicatesReport buildCoreDuplicatesReport(
            Map<String, List<ElementRef>> byCoreKeyV2,
            Map<String, List<ElementRef>> byCoreKeyV2PlusOep
    ) {
        // 1) Duplicados por coreKeyV2 (ambigüedad: “hay varios candidatos”)
        List<Map<String, Object>> dupCore = new ArrayList<>();
        List<Map<String, Object>> ambiguous = new ArrayList<>();

        for (Map.Entry<String, List<ElementRef>> e : byCoreKeyV2.entrySet()) {
            List<ElementRef> list = e.getValue();
            if (list.size() <= 1) continue;

            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("coreKeyV2", e.getKey());
            entry.put("size", list.size());
            entry.put("nids", list.stream().map(r -> r.nid == null ? "(null)" : r.nid).collect(Collectors.toList()));
            entry.put("oepSigs", list.stream().map(r -> r.oepSig == null ? "" : r.oepSig).distinct().collect(Collectors.toList()));
            dupCore.add(entry);

            // Ambiguo si existen múltiples oepSig distintos
            long distinctOep = list.stream().map(r -> r.oepSig == null ? "" : r.oepSig).distinct().count();
            if (distinctOep > 1) {
                Map<String, Object> amb = new LinkedHashMap<>();
                amb.put("coreKeyV2", e.getKey());
                amb.put("size", list.size());
                amb.put("distinctOepSigCount", distinctOep);

                // lista detallada nid + oepSig + changed
                List<Map<String, Object>> details = new ArrayList<>();
                for (ElementRef r : list) {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("nid", r.nid == null ? "(null)" : r.nid);
                    d.put("oepSig", r.oepSig == null ? "" : r.oepSig);
                    d.put("changed", r.changed == null ? "(null)" : r.changed);
                    details.add(d);
                }
                amb.put("items", details);
                ambiguous.add(amb);
            }
        }

        dupCore.sort((a, b) -> Integer.compare((int) b.get("size"), (int) a.get("size")));
        ambiguous.sort((a, b) -> Integer.compare((int) b.get("size"), (int) a.get("size")));

        // 2) Duplicados reales coreKeyV2+oepSig
        List<DuplicateGroup> dupCorePlusOepGroups = new ArrayList<>();
        for (Map.Entry<String, List<ElementRef>> e : byCoreKeyV2PlusOep.entrySet()) {
            if (e.getValue().size() > 1) {
                dupCorePlusOepGroups.add(new DuplicateGroup(e.getKey(), e.getValue()));
            }
        }
        dupCorePlusOepGroups.sort((a1, a2) -> Integer.compare(a2.items.size(), a1.items.size()));

        DuplicatesSplit split = splitDuplicatesByChanged(dupCorePlusOepGroups);

        return new CoreDuplicatesReport(dupCore, ambiguous, split);
    }

    // -------------------- Split duplicates by changed --------------------

    private static class DuplicatesSplit {
        final List<Map<String, Object>> sameChangedGroups;
        final List<Map<String, Object>> diffChangedGroups;

        DuplicatesSplit(List<Map<String, Object>> sameChangedGroups, List<Map<String, Object>> diffChangedGroups) {
            this.sameChangedGroups = sameChangedGroups;
            this.diffChangedGroups = diffChangedGroups;
        }
    }

    private static DuplicatesSplit splitDuplicatesByChanged(List<DuplicateGroup> groups) {
        List<Map<String, Object>> same = new ArrayList<>();
        List<Map<String, Object>> diff = new ArrayList<>();

        for (DuplicateGroup g : groups) {
            Set<String> changedSet = new LinkedHashSet<>();
            for (ElementRef r : g.items) {
                changedSet.add(r.changed == null ? "(null)" : r.changed);
            }

            if (changedSet.size() <= 1) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("key", g.key);
                entry.put("size", g.items.size());
                entry.put("changed", changedSet.isEmpty() ? "(null)" : changedSet.iterator().next());
                entry.put("nids", g.items.stream().map(r -> r.nid == null ? "(null)" : r.nid).collect(Collectors.toList()));
                same.add(entry);
            } else {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("key", g.key);
                entry.put("size", g.items.size());
                entry.put("changedValues", new ArrayList<>(changedSet));
                entry.put("nids", g.items.stream().map(r -> r.nid == null ? "(null)" : r.nid).collect(Collectors.toList()));

                List<Map<String, Object>> nidChanged = new ArrayList<>();
                for (ElementRef r : g.items) {
                    Map<String, Object> nc = new LinkedHashMap<>();
                    nc.put("nid", r.nid == null ? "(null)" : r.nid);
                    nc.put("changed", r.changed == null ? "(null)" : r.changed);
                    nc.put("oepSig", r.oepSig == null ? "" : r.oepSig);
                    nidChanged.add(nc);
                }
                entry.put("nid_changed", nidChanged);
                diff.add(entry);
            }
        }

        same.sort((a, b) -> Integer.compare((int) b.get("size"), (int) a.get("size")));
        diff.sort((a, b) -> Integer.compare((int) b.get("size"), (int) a.get("size")));

        return new DuplicatesSplit(same, diff);
    }

    // -------------------- Keys --------------------

    /** Key legacy (igual que antes) */
    private static String buildKeyV3(String cuerpo, String especialidad, String accessSig, String vacancies) {
        if (isBlank(cuerpo) || isBlank(especialidad) || isBlank(accessSig) || isBlank(vacancies)) return null;
        return cuerpo + "||" + especialidad + "||acc=" + accessSig + "||vac=" + vacancies;
    }

    /** CoreKeyV2 (igual que el merge actual sin oep) */
    private static String buildCoreKeyV2(String cuerpo, String especialidad, String accessSig, String vacancies) {
        if (isBlank(cuerpo) || isBlank(especialidad) || isBlank(accessSig) || isBlank(vacancies)) return null;
        return cuerpo + "||" + especialidad + "||acc=" + accessSig + "||vac=" + vacancies;
    }

    // -------------------- field_taxo_acceso parsing --------------------

    private static class AccessInfo {
        final String access;
        final String parentAccess;

        AccessInfo(String access, String parentAccess) {
            this.access = access;
            this.parentAccess = parentAccess;
        }
    }

    private static AccessInfo readAccessInfo(ObjectNode obj) {
        String access = null;
        String parentAccess = null;

        JsonNode accesoArr = obj.get("field_taxo_acceso");
        if (accesoArr != null && accesoArr.isArray() && accesoArr.size() > 0) {
            JsonNode a0 = accesoArr.get(0);
            access = text(a0.get("access"));

            JsonNode parentArr = a0.get("parent");
            if (parentArr != null && parentArr.isArray() && parentArr.size() > 0) {
                parentAccess = text(parentArr.get(0).get("access"));
            }
        }
        return new AccessInfo(access, parentAccess);
    }

    private static String buildAccessSignature(String access, String parentAccess) {
        access = norm(access);
        parentAccess = norm(parentAccess);

        if (isBlank(access) && isBlank(parentAccess)) return null;
        if (isBlank(parentAccess)) return access;
        if (isBlank(access)) return parentAccess;

        if (access.compareTo(parentAccess) <= 0) return access + "|" + parentAccess;
        return parentAccess + "|" + access;
    }

    private static String normalizeVacancies(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        try {
            int v = (int) Double.parseDouble(s);
            return String.valueOf(v);
        } catch (Exception ignore) {
            return s;
        }
    }

    private static String norm(String s) {
        return s == null ? null : s.trim();
    }

    // -------------------- OEP parsing + signature --------------------

    private static class OepInfo {
        final int rawEntriesCount;
        final int allParsedYearsCount;
        final int filteredYearsCount;
        final Integer minYearAll;
        final Integer maxYearAll;

        OepInfo(int rawEntriesCount, int allParsedYearsCount, int filteredYearsCount,
                Integer minYearAll, Integer maxYearAll) {
            this.rawEntriesCount = rawEntriesCount;
            this.allParsedYearsCount = allParsedYearsCount;
            this.filteredYearsCount = filteredYearsCount;
            this.minYearAll = minYearAll;
            this.maxYearAll = maxYearAll;
        }
    }

    private static OepInfo readOeps(ObjectNode obj, int minOepYear) {
        int raw = 0;
        List<Integer> yearsAll = new ArrayList<>();
        List<Integer> yearsFiltered = new ArrayList<>();

        JsonNode arr = obj.get("field_taxo_oep");
        if (arr != null && arr.isArray()) {
            for (JsonNode it : arr) {
                raw++;
                Integer y = extractYear(text(it.get("oep")));
                if (y != null) {
                    yearsAll.add(y);
                    if (y >= minOepYear) yearsFiltered.add(y);
                }
            }
        }

        Integer minAll = yearsAll.isEmpty() ? null : yearsAll.stream().min(Integer::compareTo).orElse(null);
        Integer maxAll = yearsAll.isEmpty() ? null : yearsAll.stream().max(Integer::compareTo).orElse(null);

        return new OepInfo(raw, yearsAll.size(), yearsFiltered.size(), minAll, maxAll);
    }

    private static Integer extractYear(String raw) {
        if (raw == null) return null;
        Matcher m = YEAR_PATTERN.matcher(raw);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (Exception ignore) {
                return null;
            }
        }
        return null;
    }

    /**
     * Firma de OEP basada en AÑOS extraídos (orden-independiente, distinct, ordenados).
     * Ej:
     *  ["2021-ESTABILIZACIÓN","2019-ESTABILIZACIÓN","2019-ESTABILIZACIÓN-TREBEP"] => "2019|2021"
     *  ["2023","2022"] => "2022|2023"
     *  [] o sin años => ""
     */
    private static String buildOepSignature(ObjectNode obj) {
        JsonNode arr = obj.get("field_taxo_oep");
        if (arr == null || !arr.isArray() || arr.size() == 0) return "";

        Set<Integer> years = new HashSet<>();
        for (JsonNode it : arr) {
            Integer y = extractYear(text(it.get("oep")));
            if (y != null) years.add(y);
        }
        if (years.isEmpty()) return "";

        List<Integer> sorted = new ArrayList<>(years);
        sorted.sort(Integer::compareTo);

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) sb.append('|');
            sb.append(sorted.get(i));
        }
        return sb.toString();
    }

    // -------------------- Report JSON --------------------

    private static File buildDefaultReportFile(String outDir) {
        String dir = (outDir == null || outDir.isBlank()) ? DEFAULT_OUT_DIR : outDir;
        String filename = t10_CheckWs45Anexar.class.getSimpleName() + ".report.json";
        return new File(dir, filename);
    }

    private static void writeReportJson(ObjectMapper mapper,
                                        File outFile,
                                        Stats stats,
                                        ArrayNode missingOrEmptyFieldTaxoOep,
                                        ArrayNode withoutOepAfterMinFilter,
                                        ArrayNode elementsWithoutKey,
                                        ArrayNode elementsWithoutKeyV3_nids,
                                        ArrayNode missingEspecialidad_nids,
                                        ArrayNode withoutOepAfterMinFilter_nids,
                                        DuplicatesSplit splitLegacy,
                                        CoreDuplicatesReport coreReport) throws IOException {

        ObjectNode root = mapper.createObjectNode();

        String comment = ""
                + "Reporte de control del dataset tras el merge.\n"
                + "\n"
                + "Este JSON contiene estadísticas y listados para detectar problemas de importación, claves incompletas\n"
                + "y duplicados.\n"
                + "\n"
                + "LEGACY:\n"
                + " - duplicatesAfterMerge_sameChanged / diffChanged: duplicados por Key V3 SIN considerar OEP.\n"
                + "\n"
                + "NUEVO (alineado con el merge):\n"
                + " - duplicatesByCoreKeyV2: grupos donde hay más de un elemento para el mismo CoreKeyV2.\n"
                + " - ambiguousCoreKeyV2Groups: CoreKeyV2 con múltiples oepSig distintos (hay varios candidatos).\n"
                + " - duplicatesByCoreKeyV2_OepSig_*: duplicados REALES considerando OEP (CoreKeyV2+oepSig).\n";

        root.put("_comment", comment);

        root.put("inputFile", stats.inputPath);
        root.put("minOepFilterYear", stats.minOepFilter);
        root.put("totalElements", stats.totalElements);
        root.put("elapsedMs", stats.elapsedMs);

        ObjectNode counts = mapper.createObjectNode();
        counts.put("uniqueKeysV3", stats.uniqueKeys);
        counts.put("duplicateGroupsV3", stats.duplicateGroups);
        counts.put("duplicatedElementsV3", stats.duplicatedElements);
        counts.put("elementsWithoutKeyV3", stats.elementsWithoutKey);

        counts.put("missingOrEmptyFieldTaxoOep_count", missingOrEmptyFieldTaxoOep.size());
        counts.put("withoutOepAfterMinFilter_count", withoutOepAfterMinFilter.size());

        counts.put("duplicatesAfterMerge_sameChanged_count", splitLegacy.sameChangedGroups.size());
        counts.put("duplicatesAfterMerge_diffChanged_count", splitLegacy.diffChangedGroups.size());

        // NUEVO counts
        counts.put("duplicatesByCoreKeyV2_count", coreReport.duplicatesByCoreKeyV2.size());
        counts.put("ambiguousCoreKeyV2Groups_count", coreReport.ambiguousCoreKeyV2Groups.size());
        counts.put("duplicatesByCoreKeyV2_OepSig_sameChanged_count", coreReport.byCoreKeyV2PlusOepSplit.sameChangedGroups.size());
        counts.put("duplicatesByCoreKeyV2_OepSig_diffChanged_count", coreReport.byCoreKeyV2PlusOepSplit.diffChangedGroups.size());

        root.set("counts", counts);

        // Arrays de NIDs solicitados
        root.set("elementsWithoutKeyV3_nids", elementsWithoutKeyV3_nids);
        root.set("missingEspecialidad_nids", missingEspecialidad_nids);
        root.set("withoutOepAfterMinFilter_nids", withoutOepAfterMinFilter_nids);

        // Listas completas de elementos
        root.set("missingOrEmptyFieldTaxoOep", missingOrEmptyFieldTaxoOep);
        root.set("withoutOepAfterMinFilter", withoutOepAfterMinFilter);
        root.set("elementsWithoutKey", elementsWithoutKey);

        // Duplicados legacy
        root.set("duplicatesAfterMerge_sameChanged", mapper.valueToTree(splitLegacy.sameChangedGroups));
        root.set("duplicatesAfterMerge_diffChanged", mapper.valueToTree(splitLegacy.diffChangedGroups));

        // NUEVO: Duplicados/ambigüedad por CoreKeyV2 + OEP
        root.set("duplicatesByCoreKeyV2", mapper.valueToTree(coreReport.duplicatesByCoreKeyV2));
        root.set("ambiguousCoreKeyV2Groups", mapper.valueToTree(coreReport.ambiguousCoreKeyV2Groups));
        root.set("duplicatesByCoreKeyV2_OepSig_sameChanged", mapper.valueToTree(coreReport.byCoreKeyV2PlusOepSplit.sameChangedGroups));
        root.set("duplicatesByCoreKeyV2_OepSig_diffChanged", mapper.valueToTree(coreReport.byCoreKeyV2PlusOepSplit.diffChangedGroups));

        // Stats extra
        root.set("summaryStats", stats.toSummaryNode(mapper));
        root.set("topDistributions", stats.toTopDistributionsNode(mapper, 50));

        File dir = outFile.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();

        mapper.writeValue(outFile, root);
    }

    // -------------------- Console --------------------

    private static void printConsole(Stats s, CoreDuplicatesReport coreReport) {
        System.out.println("======================================");
        System.out.println("      CHECK IMPORT (KeyV3 + OEP)");
        System.out.println("======================================");
        System.out.println("Fichero                        : " + s.inputPath);
        System.out.println("Elementos totales              : " + s.totalElements);
        System.out.println("Elementos NO objeto            : " + s.nonObjectElements);
        System.out.println("Filtro OEP (minYear)           : " + s.minOepFilter);
        System.out.println("--------------------------------------");
        System.out.println("LEGACY (Key V3 sin OEP)");
        System.out.println("  Keys V3 únicas               : " + s.uniqueKeys);
        System.out.println("  Grupos duplicados            : " + s.duplicateGroups);
        System.out.println("  Elementos en duplicados      : " + s.duplicatedElements);
        System.out.println("  Elementos sin key V3         : " + s.elementsWithoutKey);
        System.out.println("--------------------------------------");
        System.out.println("NUEVO (CoreKeyV2 + OEP)");
        System.out.println("  CoreKeyV2 con >1 elemento     : " + coreReport.duplicatesByCoreKeyV2.size());
        System.out.println("  CoreKeyV2 ambiguos (>1 oepSig): " + coreReport.ambiguousCoreKeyV2Groups.size());
        System.out.println("  Duplicados reales (core+oep)  : "
                + (coreReport.byCoreKeyV2PlusOepSplit.sameChangedGroups.size()
                + coreReport.byCoreKeyV2PlusOepSplit.diffChangedGroups.size()));
        System.out.println("--------------------------------------");
        System.out.println("Faltantes:");
        System.out.println("  missing cuerpo               : " + s.missingCuerpo);
        System.out.println("  missing especialidad         : " + s.missingEspecialidad);
        System.out.println("  missing n_vacancies_total    : " + s.missingVacancies);
        System.out.println("  missing accessSig            : " + s.missingAccessSig);
        System.out.println("  missing/empty field_taxo_oep : " + s.missingOepArrayOrUnparseable);
        System.out.println("  sin oep tras filtro >=min    : " + s.noOepAfterMinFilter);
        System.out.println("--------------------------------------");
        System.out.println("Tiempo total (ms)              : " + s.elapsedMs);
        System.out.println("======================================");
    }

    // -------------------- IO --------------------

    private static ArrayNode readArray(ObjectMapper mapper, File f) throws IOException {
        JsonNode root = mapper.readTree(f);
        if (root == null || !root.isArray()) {
            throw new IllegalArgumentException("El JSON debe ser un array en: " + f.getAbsolutePath());
        }
        return (ArrayNode) root;
    }

    private static String text(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (n.isTextual()) return n.asText();
        if (n.isNumber()) return n.asText();
        return n.toString();
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static Integer min(Integer a, Integer b) {
        if (a == null) return b;
        if (b == null) return a;
        return Math.min(a, b);
    }

    private static Integer max(Integer a, Integer b) {
        if (a == null) return b;
        if (b == null) return a;
        return Math.max(a, b);
    }

    // -------------------- Models --------------------

    private static class ElementRef {
        final int index;
        final String nid;
        final String changed;
        final String cuerpo;
        final String especialidad;
        final String accessSig;
        final String vacancies;
        final String oepSig;

        ElementRef(int index, String nid, String changed,
                   String cuerpo, String especialidad, String accessSig, String vacancies,
                   String oepSig) {
            this.index = index;
            this.nid = nid;
            this.changed = changed;
            this.cuerpo = cuerpo;
            this.especialidad = especialidad;
            this.accessSig = accessSig;
            this.vacancies = vacancies;
            this.oepSig = oepSig;
        }
    }

    private static class DuplicateGroup {
        final String key;
        final List<ElementRef> items;

        DuplicateGroup(String key, List<ElementRef> items) {
            this.key = key;
            this.items = items;
        }
    }

    private static class Stats {
        final String inputPath;
        final int minOepFilter;
        final int totalElements;

        long elapsedMs;

        int nonObjectElements = 0;

        int uniqueKeys = 0;
        int duplicateGroups = 0;
        int duplicatedElements = 0;

        int elementsWithoutKey = 0;

        int missingCuerpo = 0;
        int missingEspecialidad = 0;
        int missingVacancies = 0;
        int missingAccessSig = 0;

        int missingOepArrayOrUnparseable = 0;
        int noOepAfterMinFilter = 0;

        long totalOepRawEntries = 0;
        long totalOepParsedYears = 0;
        long totalOepParsedYearsFiltered = 0;
        Integer minOepOverall = null;
        Integer maxOepOverall = null;

        Map<String, Integer> cuerpoCount = new HashMap<>();
        Map<String, Integer> especialidadCount = new HashMap<>();
        Map<String, Integer> accessSigCount = new HashMap<>();
        Map<String, Integer> vacanciesCount = new HashMap<>();

        Stats(String inputPath, int minOepFilter, int totalElements) {
            this.inputPath = inputPath;
            this.minOepFilter = minOepFilter;
            this.totalElements = totalElements;
        }

        ObjectNode toSummaryNode(ObjectMapper mapper) {
            ObjectNode n = mapper.createObjectNode();
            n.put("input", inputPath);
            n.put("minOepFilter", minOepFilter);
            n.put("totalElements", totalElements);
            n.put("nonObjectElements", nonObjectElements);

            n.put("uniqueKeysV3", uniqueKeys);
            n.put("duplicateGroupsV3", duplicateGroups);
            n.put("duplicatedElementsV3", duplicatedElements);
            n.put("elementsWithoutKeyV3", elementsWithoutKey);

            ObjectNode missing = mapper.createObjectNode();
            missing.put("missingCuerpo", missingCuerpo);
            missing.put("missingEspecialidad", missingEspecialidad);
            missing.put("missingVacancies", missingVacancies);
            missing.put("missingAccessSig", missingAccessSig);
            missing.put("missingOepArrayOrUnparseable", missingOepArrayOrUnparseable);
            missing.put("noOepAfterMinFilter", noOepAfterMinFilter);
            n.set("missingFields", missing);

            ObjectNode oep = mapper.createObjectNode();
            oep.put("totalOepRawEntries", totalOepRawEntries);
            oep.put("totalOepParsedYears", totalOepParsedYears);
            oep.put("totalOepParsedYearsFiltered", totalOepParsedYearsFiltered);
            if (minOepOverall != null) oep.put("minObservedYear", minOepOverall);
            if (maxOepOverall != null) oep.put("maxObservedYear", maxOepOverall);
            n.set("oepStats", oep);

            n.put("elapsedMs", elapsedMs);
            return n;
        }

        ObjectNode toTopDistributionsNode(ObjectMapper mapper, int topN) {
            ObjectNode n = mapper.createObjectNode();
            n.set("cuerpoTop", topMap(mapper, cuerpoCount, topN));
            n.set("especialidadTop", topMap(mapper, especialidadCount, topN));
            n.set("accessSigTop", topMap(mapper, accessSigCount, topN));
            n.set("vacanciesTop", topMap(mapper, vacanciesCount, topN));
            return n;
        }

        ArrayNode topMap(ObjectMapper mapper, Map<String, Integer> map, int topN) {
            ArrayNode arr = mapper.createArrayNode();
            map.entrySet().stream()
                    .sorted((e1, e2) -> Integer.compare(e2.getValue(), e1.getValue()))
                    .limit(topN)
                    .forEach(e -> {
                        ObjectNode o = mapper.createObjectNode();
                        o.put("value", e.getKey());
                        o.put("count", e.getValue());
                        arr.add(o);
                    });
            return arr;
        }
    }

    // -------------------- Args --------------------

    private static class Args {
        final File inputFile;
        final int minOep;
        final String outDir;

        private Args(File inputFile, int minOep, String outDir) {
            this.inputFile = inputFile;
            this.minOep = minOep;
            this.outDir = outDir;
        }

        static Args parse(String[] args) {
            if (args == null || args.length < 1) {
                throw new IllegalArgumentException(
                        "Uso: java t10_CheckWs45Anexar [--minOep 2016] [--outDir /ruta/output] input.json");
            }

            Integer minOep = 2016;
            String outDir = null;

            List<String> positional = new ArrayList<>();
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                if ("--minOep".equals(a)) {
                    if (i + 1 >= args.length) throw new IllegalArgumentException("--minOep requiere entero");
                    minOep = Integer.parseInt(args[++i]);
                } else if ("--outDir".equals(a)) {
                    if (i + 1 >= args.length) throw new IllegalArgumentException("--outDir requiere ruta");
                    outDir = args[++i];
                } else {
                    positional.add(a);
                }
            }

            if (positional.size() != 1) {
                throw new IllegalArgumentException(
                        "Uso: java t10_CheckWs45Anexar [--minOep 2016] [--outDir /ruta/output] input.json");
            }

            return new Args(new File(positional.get(0)), minOep, outDir);
        }
    }
}
