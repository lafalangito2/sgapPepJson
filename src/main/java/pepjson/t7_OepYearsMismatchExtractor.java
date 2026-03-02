package pepjson;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class t7_OepYearsMismatchExtractor {

    // Captura tokens tipo 2019 o 20 (2 dígitos)
    private static final Pattern YEAR_TOKEN_PATTERN = Pattern.compile("\\b(\\d{4}|\\d{2})\\b");

    public static void main(String[] rawArgs) throws Exception {
        String[] args = cleanArgs(rawArgs);

        boolean debug = false;
        List<String> positional = new ArrayList<>();
        for (String a : args) {
            if ("--debug".equalsIgnoreCase(a)) debug = true;
            else positional.add(a);
        }

        if (positional.size() < 2) {
            System.err.println("Uso: java OepYearsMismatchExtractor [--debug] <input_TRANSFORMADO.json> <output_mismatches.json>");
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
        int mismatches = 0;
        int noFuenteYears = 0;
        int noOep = 0;

        List<Map<String, Object>> bad = new ArrayList<>();

        for (Map<String, Object> rec : dataset) {
            Map<String, Object> meta = getMetaMap(rec);
            String fuente = meta == null ? null : asString(meta.get("fuente"));

            List<Integer> fuenteYears = parseYearsSmart(fuente);
            if (fuenteYears.isEmpty()) {
                noFuenteYears++;
                continue; // requisito: solo comprobamos si "fuente" aporta años
            }

            List<Integer> oepYears = readFieldTaxoOepYears(rec);
            if (oepYears.isEmpty()) {
                noOep++;
                // Si hay fuente pero no hay field_taxo_oep -> mismatch seguro
                mismatches++;
                attachMismatchInfo(rec, fuente, fuenteYears, oepYears);
                bad.add(rec);
                continue;
            }

            // deben coincidir exactamente (mismos años, mismo orden desc)
            if (!fuenteYears.equals(oepYears)) {
                mismatches++;
                attachMismatchInfo(rec, fuente, fuenteYears, oepYears);
                bad.add(rec);
            }
        }

        // Guardar
        File outFile = new File(outPath);
        File parent = outFile.getParentFile();
        if (parent != null) parent.mkdirs();

        mapper.writerWithDefaultPrettyPrinter().writeValue(outFile, bad);

        if (debug) {
            System.out.println("DEBUG: total entrada = " + total);
            System.out.println("DEBUG: mismatches (fuente vs field_taxo_oep) = " + mismatches);
            System.out.println("DEBUG: registros sin años en fuente = " + noFuenteYears);
            System.out.println("DEBUG: registros con fuente pero sin field_taxo_oep = " + noOep);
            System.out.println("DEBUG: total salida (mismatches) = " + bad.size());
        }

        System.out.println("OK. Generado: " + outPath);
    }

    // -----------------------------
    // Lee field_taxo_oep -> [2023,2022,...] (desc)
    // -----------------------------
    @SuppressWarnings("unchecked")
    private static List<Integer> readFieldTaxoOepYears(Map<String, Object> rec) {
        Object o = rec.get("field_taxo_oep");
        if (!(o instanceof List<?> list) || list.isEmpty()) return List.of();

        Set<Integer> years = new HashSet<>();
        for (Object it : list) {
            if (it instanceof Map<?, ?> pm) {
                Map<String, Object> m = (Map<String, Object>) pm;
                String y = asString(m.get("oep"));
                if (y == null) continue;
                try {
                    years.add(Integer.parseInt(y.trim()));
                } catch (Exception ignored) {}
            }
        }

        if (years.isEmpty()) return List.of();

        List<Integer> sorted = new ArrayList<>(years);
        sorted.sort(Comparator.reverseOrder());
        return sorted;
    }

    // -----------------------------
    // Parser tolerante:
    // - "OEP 2017/2018/2019" => [2019,2018,2017]
    // - "2018-2019" => [2019,2018]
    // - "Oferta Pública 2019-20-21" => [2021,2020,2019]
    // -----------------------------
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

        // únicos + ordenar desc
        Set<Integer> uniq = new HashSet<>(out);
        List<Integer> sorted = new ArrayList<>(uniq);
        sorted.sort(Comparator.reverseOrder());
        return sorted;
    }

    // -----------------------------
    // Añade info de auditoría al propio registro (opcional pero útil)
    // -----------------------------
    private static void attachMismatchInfo(Map<String, Object> rec, String fuenteRaw, List<Integer> fuenteYears, List<Integer> oepYears) {
        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("fuente_raw", fuenteRaw);
        audit.put("fuente_years", fuenteYears);
        audit.put("field_taxo_oep_years", oepYears);
        rec.put("_oep_years_mismatch", audit);
    }

    // -----------------------------
    // Helpers
    // -----------------------------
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
}
