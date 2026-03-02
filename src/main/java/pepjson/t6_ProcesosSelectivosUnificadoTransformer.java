package pepjson;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class t6_ProcesosSelectivosUnificadoTransformer {

    // Captura tokens tipo 2019 o 20 (2 digitos)
    private static final Pattern YEAR_TOKEN_PATTERN = Pattern.compile("(?<!\\d)((?:19|20)\\d{2}|\\d{2})(?!\\d)");
    // Convocatoria (BOJA): extrae numero BOJA y ano (4 digitos) para montar enlace eBOJA
    // Ejemplo: "Boja 221, de 15 de noviembre de 2019" => num=221, year=2019
    private static final Pattern BOJA_NUM_YEAR_PATTERN = Pattern.compile("(?i)\\bboja\\b[^0-9]*(\\d{1,4}).*?(\\d{4})");
    private static final String EBOJA_BASE = "https://juntadeandalucia.es/eboja/";

    public static void main(String[] rawArgs) throws Exception {
        String[] args = cleanArgs(rawArgs);

        boolean debug = false;
        List<String> positional = new ArrayList<>();
        for (String a : args) {
            if ("--debug".equalsIgnoreCase(a)) debug = true;
            else positional.add(a);
        }

        if (positional.size() < 2) {
            System.err.println("Uso: java ProcesosSelectivosUnificadoTransformer [--debug] <input_dataset.json|resource> <output_dataset.json>");
            System.exit(1);
        }

        String inPath = positional.get(0);
        String outPath = positional.get(1);

        ObjectMapper mapper = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

        List<Map<String, Object>> dataset = readDataset(mapper, inPath);

        int total = dataset.size();
        int changedRecords = 0;

        int cuerpoEspUpdated = 0;
        int oepUpdated = 0;
        int convocatoriaLinkUpdated = 0;

        int missingCategoria = 0;
        int missingTitulo = 0;
        int missingMeta = 0;

        // Auditoria de discrepancias
        int mismatchFuenteVsOep = 0;
        int mismatchFuenteVsOferta = 0;
        List<String> mismatchLines = new ArrayList<>();

        for (Map<String, Object> rec : dataset) {
            boolean changed = false;

            String nid = asString(rec.get("nid"));

            String categoria = asString(rec.get("categoria"));
            if (categoria == null) missingCategoria++;

            String titulo = asString(rec.get("titulo"));
            if (titulo == null) missingTitulo++;

            Map<String, Object> meta = getMetaMap(rec);
            if (meta == null) missingMeta++;

            // 0) Enlace a convocatoria (eBOJA): convocatoria_enlace
            String convocatoriaRaw = firstNonNull(
                    meta == null ? null : asString(meta.get("Convocatoria")),
                    meta == null ? null : asString(meta.get("convocatoria")),
                    meta == null ? null : asString(meta.get("CONVOCATORIA")),
                    asString(rec.get("Convocatoria")),
                    asString(rec.get("convocatoria"))
            );
            String convocatoriaEnlace = buildConvocatoriaEnlace(convocatoriaRaw);
            if (convocatoriaEnlace != null) {
                String prev = asString(rec.get("convocatoria_enlace"));
                if (!Objects.equals(prev, convocatoriaEnlace)) {
                    rec.put("convocatoria_enlace", convocatoriaEnlace);
                    convocatoriaLinkUpdated++;
                    changed = true;
                }
            }

            // 1) cuerpo / especialidad
            CuerpoEspecialidad ce = computeCuerpoEspecialidad(categoria, titulo, meta);

            if (ce != null) {
                boolean local = false;

                if (ce.cuerpo != null && !Objects.equals(asString(rec.get("cuerpo")), ce.cuerpo)) {
                    rec.put("cuerpo", ce.cuerpo);
                    local = true;
                }
                if (ce.especialidad != null && !Objects.equals(asString(rec.get("especialidad")), ce.especialidad)) {
                    rec.put("especialidad", ce.especialidad);
                    local = true;
                }

                if (local) {
                    cuerpoEspUpdated++;
                    changed = true;
                }
            }

            // 2) OEP: generar field_taxo_oep y auditar coincidencia con "fuente"
            OepResult oepRes = normalizeOepFromMeta(rec, meta);

            if (oepRes.changed) {
                oepUpdated++;
                changed = true;
            }

            // Auditoria: fuente vs field_taxo_oep
            if (oepRes.fuenteYears != null && !oepRes.fuenteYears.isEmpty()) {
                if (!oepRes.fuenteYears.equals(oepRes.fieldOepYears)) {
                    mismatchFuenteVsOep++;
                    mismatchLines.add("MISMATCH fuente vs field_taxo_oep | nid=" + nid
                            + " | fuenteRaw=" + safe(oepRes.fuenteRaw)
                            + " | fuenteYears=" + oepRes.fuenteYears
                            + " | field_taxo_oep=" + oepRes.fieldOepYears);
                }
            }

            // Auditoria: fuente vs Ano de oferta publica (si existian ambos)
            if (oepRes.fuenteYears != null && !oepRes.fuenteYears.isEmpty()
                    && oepRes.ofertaYears != null && !oepRes.ofertaYears.isEmpty()) {
                if (!oepRes.fuenteYears.equals(oepRes.ofertaYears)) {
                    mismatchFuenteVsOferta++;
                    mismatchLines.add("MISMATCH fuente vs A\u00f1o de oferta p\u00fablica | nid=" + nid
                            + " | fuenteRaw=" + safe(oepRes.fuenteRaw)
                            + " | fuenteYears=" + oepRes.fuenteYears
                            + " | ofertaRaw=" + safe(oepRes.ofertaRaw)
                            + " | ofertaYears=" + oepRes.ofertaYears);
                }
            }

            if (changed) changedRecords++;
        }

        // Guardar salida
        File outFile = new File(outPath);
        File parent = outFile.getParentFile();
        if (parent != null) parent.mkdirs();

        mapper.writerWithDefaultPrettyPrinter().writeValue(outFile, dataset);

        // Debug / resumen
        if (debug) {
            System.out.println("DEBUG: total entrada = " + total);
            System.out.println("DEBUG: registros con cambios = " + changedRecords);
            System.out.println("DEBUG: convocatoria_enlace generado/actualizado (registros) = " + convocatoriaLinkUpdated);
            System.out.println("DEBUG: cuerpo/especialidad actualizados (registros) = " + cuerpoEspUpdated);
            System.out.println("DEBUG: field_taxo_oep generado/actualizado (registros) = " + oepUpdated);
            System.out.println("DEBUG: sin categoria = " + missingCategoria);
            System.out.println("DEBUG: sin titulo = " + missingTitulo);
            System.out.println("DEBUG: sin meta = " + missingMeta);

            System.out.println("DEBUG: mismatches fuente vs field_taxo_oep = " + mismatchFuenteVsOep);
            System.out.println("DEBUG: mismatches fuente vs A\u00f1o de oferta p\u00fablica = " + mismatchFuenteVsOferta);

            // Listado detallado (puede ser largo)
            for (String line : mismatchLines) {
                System.out.println("DEBUG: " + line);
            }

            System.out.println("DEBUG: total salida = " + dataset.size());
        }

        System.out.println("OK. Generado: " + outPath);
    }

    // ============================================================
    // Lectura: fichero o classpath (para src/main/resources)
    // ============================================================
    private static List<Map<String, Object>> readDataset(ObjectMapper mapper, String inPath) throws Exception {
        Path p = Paths.get(inPath);
        if (Files.exists(p)) {
            return mapper.readValue(p.toFile(), new TypeReference<List<Map<String, Object>>>() {});
        }

        // classpath (src/main/resources)
        String resName = inPath.replace('\\', '/');
        int idx = resName.indexOf("src/main/resources/");
        if (idx >= 0) {
            resName = resName.substring(idx + "src/main/resources/".length());
        }
        if (!resName.startsWith("/")) resName = "/" + resName;

        try (InputStream is = t6_ProcesosSelectivosUnificadoTransformer.class.getResourceAsStream(resName)) {
            if (is != null) {
                return mapper.readValue(is, new TypeReference<List<Map<String, Object>>>() {});
            }
        }

        throw new java.io.FileNotFoundException(
                "No se encontr\u00f3 el input ni como fichero ni como recurso en classpath. inPath=" + inPath + " (prob\u00e9 recurso " + resName + ")"
        );
    }

    // ============================================================
    // Reglas cuerpo / especialidad
    // ============================================================

    private static CuerpoEspecialidad computeCuerpoEspecialidad(String categoria, String titulo, Map<String, Object> meta) {
        String cat = categoria == null ? null : categoria.trim().toLowerCase(Locale.ROOT);
        if (cat == null) return null;

        if ("funcionarios".equals(cat)) {
            // token: "A2.2010 ..." -> token "A2.2010"
            String token = firstToken(titulo);
            if (token == null) return new CuerpoEspecialidad(null, null);

            // CORRECCION:
            // A2.2010 => cuerpo = "A2." + '2' = "A2.2"
            //           especialidad = "2010" (4 digitos), NO "010"
            CuerpoEspecialidad ce = parseFuncionarioToken(token);
            return ce;
        }

        if ("laborales".equals(cat)) {
            String procSel = meta == null ? null : asString(meta.get("Proceso Selectivo"));
            String cuerpo = extractRomanAfterGrupo(procSel);

            String especialidad = extractFirst4Digits(titulo);
            return new CuerpoEspecialidad(cuerpo, especialidad);
        }

        return null;
    }

    private record CuerpoEspecialidad(String cuerpo, String especialidad) {}

    private static CuerpoEspecialidad parseFuncionarioToken(String token) {
        if (token == null) return new CuerpoEspecialidad(null, null);
        String t = token.trim();
        if (t.isEmpty()) return new CuerpoEspecialidad(null, null);

        int dot = t.indexOf('.');
        if (dot <= 0 || dot == t.length() - 1) {
            // fallback: si viene raro, ponemos especialidad como token completo
            String cuerpoFallback = (t.length() >= 4) ? t.substring(0, 4) : null;
            return new CuerpoEspecialidad(cuerpoFallback, t);
        }

        String left = t.substring(0, dot).trim();    // "A1"
        String right = t.substring(dot + 1).trim();  // "2019"

        if (right.isEmpty()) return new CuerpoEspecialidad(null, t);

        // cuerpo = "A1." + "2" => "A1.2"
        String cuerpo = left + "." + right.charAt(0);

        // especialidad = token completo (A1.2019)
        String especialidad = t;

        return new CuerpoEspecialidad(cuerpo, especialidad);
    }

    private static String firstToken(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty()) return null;
        int idx = t.indexOf(' ');
        return idx > 0 ? t.substring(0, idx).trim() : t;
    }

    private static String extractRomanAfterGrupo(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty()) return null;

        if (t.toLowerCase(Locale.ROOT).startsWith("grupo ")) {
            String roman = t.substring(6).trim();
            return roman.isEmpty() ? null : roman;
        }
        return null;
    }

    private static String extractFirst4Digits(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.length() < 4) return null;

        int i = 0;
        while (i < t.length() && Character.isWhitespace(t.charAt(i))) i++;

        if (i + 4 <= t.length()) {
            String sub = t.substring(i, i + 4);
            if (sub.chars().allMatch(Character::isDigit)) return sub;
        }
        return null;
    }

    // ============================================================
    // OEP: generar field_taxo_oep (debe coincidir con "fuente" si existe)
    // ============================================================

    private static class OepResult {
        boolean changed;
        String fuenteRaw;
        String ofertaRaw;
        List<Integer> fuenteYears;   // desc, unicos
        List<Integer> ofertaYears;   // desc, unicos
        List<Integer> fieldOepYears; // desc, unicos
    }

    
    /**
     * Normaliza "fuente" para poder detectar casos fijos aunque haya:
     * - NBSP u otros espacios
     * - guiones raros (– — ‑ −)
     * - coma final
     * - acentos (Publica vs Pública)
     */
    private static String normalizeFuenteForMatch(String fuenteRaw) {
        if (fuenteRaw == null) return "";
        String t = stripTrailingComma(fuenteRaw).trim();

        // espacios especiales
        t = t.replace('\u00A0', ' ');

        // normalizar guiones
        t = t.replace('–', '-')
             .replace('—', '-')
             .replace('‑', '-')
             .replace('−', '-');

        // colapsar espacios
        t = t.replaceAll("\\s+", " ");

        // quitar acentos y pasar a minúsculas
        String folded = Normalizer.normalize(t, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        return folded.toLowerCase(Locale.ROOT);
    }

    private static String stripTrailingComma(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.endsWith(",")) return t.substring(0, t.length() - 1);
        return t;
    }

    @SuppressWarnings("unchecked")
    private static OepResult normalizeOepFromMeta(Map<String, Object> rec, Map<String, Object> meta) {
        OepResult r = new OepResult();
        r.changed = false;

        if (rec == null) {
            r.fuenteYears = List.of();
            r.ofertaYears = List.of();
            r.fieldOepYears = List.of();
            return r;
        }
        // meta puede ser null; en ese caso solo leemos campos a nivel raíz (rec)

        // "fuente" puede venir en meta o a nivel raíz (rec)
        r.fuenteRaw = firstNonNull(
                meta == null ? null : asString(meta.get("fuente")),
                meta == null ? null : asString(meta.get("Fuente")),
                asString(rec.get("fuente")),
                asString(rec.get("Fuente"))
        );

        // "Año de oferta pública" puede venir en meta o a nivel raíz (rec)
        r.ofertaRaw = firstNonNull(
                meta == null ? null : asString(meta.get("A\u00f1o de oferta p\u00fablica")),
                asString(rec.get("A\u00f1o de oferta p\u00fablica"))
        );

        // Reglas fijas pedidas:
        // - Siempre que aparezca "Oferta Pública 2017-18" => [2018, 2017]
        // - Siempre que aparezca "Oferta Pública 2019-20-21" => [2021, 2020, 2019]
        String fuenteTrim = stripTrailingComma(r.fuenteRaw);
        String fuenteKey = normalizeFuenteForMatch(r.fuenteRaw);

        List<Integer> yearsFuente;
        if ("Oferta Pública 2017-18".equals(fuenteTrim)
                || (fuenteTrim != null && fuenteTrim.contains("Oferta Pública 2017-18"))
                || fuenteKey.contains("oferta publica 2017-18")
                || fuenteKey.contains("oferta publica2017-18")) {
            yearsFuente = List.of(2018, 2017);
        } else if ("Oferta Pública 2019-20-21".equals(fuenteTrim)
                || (fuenteTrim != null && fuenteTrim.contains("Oferta Pública 2019-20-21"))
                || fuenteKey.contains("oferta publica 2019-20-21")
                || fuenteKey.contains("oferta publica2019-20-21")) {
            yearsFuente = List.of(2021, 2020, 2019);
        } else {
            yearsFuente = parseYearsSmart(r.fuenteRaw);
        }

        List<Integer> yearsOferta = parseYearsSmart(r.ofertaRaw);


        r.fuenteYears = yearsFuente;
        r.ofertaYears = yearsOferta;

        // REGLA: si "fuente" tiene anos, field_taxo_oep DEBE coincidir con esos anos.
        // Si no hay fuente, usamos A\u00f1o de oferta p\u00fablica.
        List<Integer> chosen = !yearsFuente.isEmpty() ? yearsFuente : yearsOferta;

        if (chosen.isEmpty()) {
            r.fieldOepYears = List.of();
            return r;
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (Integer y : chosen) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("oep", String.valueOf(y));
            out.add(o);
        }

        r.fieldOepYears = chosen;

        Object prev = rec.get("field_taxo_oep");
        boolean different = !sameOep(prev, out);

        rec.put("field_taxo_oep", out);
        r.changed = different;

        // eliminamos el campo original (transformacion)
        if (meta != null) meta.remove("A\u00f1o de oferta p\u00fablica");
        rec.remove("A\u00f1o de oferta p\u00fablica");

        return r;
    }

    /**
     * Parser tolerante:
     * - "OEP 2017/2018/2019" => [2019,2018,2017]
     * - "2018-2019" => [2019,2018]
     * - "Oferta P\u00fablica 2019-20-21" => [2021,2020,2019]
     */
    private static List<Integer> parseYearsSmart(String text) {
        if (text == null) return List.of();
        String t = text.trim();
        if (t.isEmpty() || "null".equalsIgnoreCase(t)) return List.of();

        Matcher m = YEAR_TOKEN_PATTERN.matcher(t);
        List<String> tokens = new ArrayList<>();
        while (m.find()) tokens.add(m.group(1));
        if (tokens.isEmpty()) return List.of();

        Integer baseFullYear = null;
        for (String tok : tokens) {
            if (tok.length() == 4) {
                baseFullYear = Integer.parseInt(tok);
                break;
            }
        }

        int century = 2000;
        if (baseFullYear != null) century = (baseFullYear / 100) * 100;

        List<Integer> out = new ArrayList<>();
        Integer lastFull = baseFullYear;

        for (String tok : tokens) {
            if (tok.length() == 4) {
                int y = Integer.parseInt(tok);
                out.add(y);
                lastFull = y;
            } else {
                int yy = Integer.parseInt(tok);
                int y = century + yy;

                if (lastFull != null && y < lastFull) y += 100;

                out.add(y);
                lastFull = y;
            }
        }

        // unicos + ordenar desc
        Set<Integer> uniq = new HashSet<>(out);
        List<Integer> sorted = new ArrayList<>(uniq);
        sorted.sort(Comparator.reverseOrder());
        return sorted;
    }

    @SuppressWarnings("unchecked")
    private static boolean sameOep(Object prev, List<Map<String, Object>> now) {
        if (!(prev instanceof List<?> pl)) return false;

        List<String> a = new ArrayList<>();
        for (Object o : pl) {
            if (o instanceof Map<?, ?> pm) {
                String v = asString(((Map<String, Object>) pm).get("oep"));
                if (v != null) a.add(v);
            }
        }

        List<String> b = new ArrayList<>();
        for (Map<String, Object> m : now) {
            String v = asString(m.get("oep"));
            if (v != null) b.add(v);
        }

        return a.equals(b);
    }

    // ============================================================
    // Helpers
    // ============================================================

    @SuppressWarnings("unchecked")
    private static Map<String, Object> getMetaMap(Map<String, Object> rec) {
        Object m = rec == null ? null : rec.get("meta");
        if (m instanceof Map<?, ?> mm) {
            return (Map<String, Object>) mm;
        }
        return null;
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
            if (s.equals("\\")) continue;
            cleaned.add(s);
        }
        return cleaned.toArray(new String[0]);
    }

    private static String safe(String s) {
        if (s == null) return "null";
        return s.replace("\n", " ").replace("\r", " ").trim();
    }

    private static String firstNonNull(String... vals) {
        if (vals == null) return null;
        for (String v : vals) {
            if (v != null) {
                String t = v.trim();
                if (!t.isEmpty() && !"null".equalsIgnoreCase(t)) return t;
            }
        }
        return null;
    }

    /**
     * Construye el enlace eBOJA a partir del texto de convocatoria.
     * Formato esperado (tolerante): contiene "BOJA" + numero + ano.
     * Ejemplo: "Boja 221, de 15 de noviembre de 2019" =>
     *          https://juntadeandalucia.es/eboja/2019/221/index.html
     */
    private static String buildConvocatoriaEnlace(String convocatoriaRaw) {
        if (convocatoriaRaw == null) return null;
        String t = convocatoriaRaw.trim();
        if (t.isEmpty()) return null;

        Matcher m = BOJA_NUM_YEAR_PATTERN.matcher(t);
        if (!m.find()) return null;

        String numStr = m.group(1);
        String yearStr = m.group(2);
        if (numStr == null || yearStr == null) return null;

        // Normalizar numero (p.ej. "021" -> "21")
        String bojaNum;
        try {
            bojaNum = String.valueOf(Integer.parseInt(numStr));
        } catch (NumberFormatException e) {
            bojaNum = numStr;
        }

        return EBOJA_BASE + yearStr + "/" + bojaNum + "/index.html";
    }
}
