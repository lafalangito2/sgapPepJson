package pepjson;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.*;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * t9new_Ws45FormExcell
 *
 * Fusiona documentos desde un JSON de origen hacia un JSON destino usando una tabla de correspondencias
 * nid->match contenida en un Excel.
 *
 * Args (posicionales):
 *   1) ruta_excel (opcional)                          -> .xls/.xlsx con hoja "nomb" y columnas: nid, match
 *   2) archivo_destino_in.json                         -> JSON destino de entrada (NO se modifica)
 *   3) archivo_origen.json                             -> JSON origen
 *   4) archivo_destino_out.json                        -> JSON destino de salida (resultado)
 *
 * Si se invoca con 3 args:
 *   <archivo_destino_in.json> <archivo_origen.json> <archivo_destino_out.json>
 * entonces se usa por defecto el recurso de classpath: /nomb.xls
 *
 * Si se invoca con 2 args:

 *   <archivo_destino.json> <archivo_origen.json>
 * entonces se usa por defecto el recurso de classpath: /nomb.xls
 *
 * Reglas:
 *  - Por cada fila de Excel con match != 0 y no nulo/blanco:
 *      * se buscan en ORIGEN el objeto con nid = <nid>
 *      * se buscan en DESTINO el objeto con nid = <match>
 *      * se transfieren (merge con dedupe) los docs de "monitoring" y "call" del origen al destino.
 *      * el elemento de origen usado en esta dinámica NO se transfiere entero.
 *  - El resto de elementos del archivo de origen (no usados por la dinámica) se transfieren ENTEROS
 *    al destino (se anexan al array destino).
 */
public class t9new_Ws45FormExcell {

    public static void main(String[] args) throws Exception {
        Args a = Args.parse(args);

        ObjectMapper mapper = new ObjectMapper(new JsonFactory().enable(JsonParser.Feature.ALLOW_COMMENTS));

        ArrayNode dst = (ArrayNode) mapper.readTree(new File(a.dstInPath));
        ArrayNode src = (ArrayNode) mapper.readTree(new File(a.srcPath));

        Map<String, String> nidToMatch = readNidMatchFromExcel(a.excelPath);

        // Index destino por nid
        Map<String, ObjectNode> dstByNid = new HashMap<>();
        for (JsonNode n : dst) {
            if (n instanceof ObjectNode) {
                ObjectNode o = (ObjectNode) n;
                String nid = text(o.get("nid"));
                if (!nid.isBlank() && !dstByNid.containsKey(nid)) dstByNid.put(nid, o);
            }
        }

        // Index origen por nid (pero también guardamos el array original para anexar los no consumidos)
        Map<String, ObjectNode> srcByNid = new HashMap<>();
        for (JsonNode n : src) {
            if (n instanceof ObjectNode) {
                ObjectNode o = (ObjectNode) n;
                String nid = text(o.get("nid"));
                if (!nid.isBlank() && !srcByNid.containsKey(nid)) srcByNid.put(nid, o);
            }
        }

        Stats st = new Stats();
        st.dstInSize = dst.size();
        st.srcInSize = src.size();
        st.excelPairs = nidToMatch.size();

        Set<String> srcConsumedNids = new HashSet<>();

        // 1) Transferencias dirigidas por Excel
        for (Map.Entry<String, String> e : nidToMatch.entrySet()) {
            String srcNid = e.getKey();
            String dstNid = e.getValue();

            ObjectNode srcObj = srcByNid.get(srcNid);
            ObjectNode dstObj = dstByNid.get(dstNid);

            if (srcObj == null) {
                st.excelSrcMissing++;
                continue;
            }
            if (dstObj == null) {
                st.excelDstMissing++;
                continue;
            }

            int addMon = mergeDocsArrayOrDocsObject(mapper, srcObj, dstObj, "monitoring", st);
            int addCall = mergeDocsArrayOrDocsObject(mapper, srcObj, dstObj, "call", st);

            // Consideramos consumido si aparece en Excel y existe en dst.
            // (Aunque no aporte docs nuevos, por la especificación "añadir los documentos" y la transferencia dirigida.)
            srcConsumedNids.add(srcNid);
            st.mappedRowsApplied++;
            st.monitoringDocsAdded += addMon;
            st.callDocsAdded += addCall;
        }

        // 2) El resto del origen se transfiere entero (anexado al destino)
        int appended = 0;
        for (JsonNode n : src) {
            if (n instanceof ObjectNode) {
                String nid = text(((ObjectNode) n).get("nid"));
                if (!nid.isBlank() && srcConsumedNids.contains(nid)) {
                    st.srcConsumed++;
                    continue;
                }
            }
            dst.add(n.deepCopy());
            appended++;
        }
        st.srcAppendedWhole = appended;
        st.dstOutSize = dst.size();

        mapper.writerWithDefaultPrettyPrinter().writeValue(new File(a.dstOutPath), dst);

        printStats(a, st);
    }

    // ===================== EXCEL =====================

    private static Map<String, String> readNidMatchFromExcel(String excelPathOrResource) throws IOException {
        try (InputStream in = openExcelStream(excelPathOrResource)) {
            if (in == null) throw new FileNotFoundException("No se pudo abrir el Excel: " + excelPathOrResource);

            Workbook wb;
            try {
                wb = WorkbookFactory.create(in);
            } catch (Exception ex) {
                // Fallback por si es un .xls antiguo y WorkbookFactory falla en algún entorno
                wb = new HSSFWorkbook(in);
            }

            Sheet sh = wb.getSheet("nomb");
            if (sh == null) throw new IllegalArgumentException("El Excel no contiene la hoja 'nomb'.");

            int headerRowIdx = sh.getFirstRowNum();
            Row header = sh.getRow(headerRowIdx);
            if (header == null) throw new IllegalArgumentException("La hoja 'nomb' no tiene cabecera.");

            int colNid = -1, colMatch = -1;
            for (Cell c : header) {
                String v = cellAsString(c).trim().toLowerCase(Locale.ROOT);
                if (v.equals("nid")) colNid = c.getColumnIndex();
                if (v.equals("match")) colMatch = c.getColumnIndex();
            }
            if (colNid < 0 || colMatch < 0) {
                throw new IllegalArgumentException("La hoja 'nomb' debe tener columnas 'nid' y 'match'.");
            }

            Map<String, String> out = new LinkedHashMap<>();
            int last = sh.getLastRowNum();
            for (int r = headerRowIdx + 1; r <= last; r++) {
                Row row = sh.getRow(r);
                if (row == null) continue;

                String nid = cellAsString(row.getCell(colNid)).trim();
                String match = cellAsString(row.getCell(colMatch)).trim();

                if (nid.isBlank()) continue;
                if (match.isBlank()) continue;
                if (isZero(match)) continue;

                out.put(nid, match);
            }

            wb.close();
            return out;
        }
    }

    private static boolean isZero(String s) {
        try {
            return Double.parseDouble(s.replace(',', '.')) == 0.0;
        } catch (Exception ignore) {
            return s.trim().equals("0");
        }
    }

    private static InputStream openExcelStream(String excelPathOrResource) throws IOException {
        if (excelPathOrResource == null) return null;

        // 1) Ruta de fichero existente
        Path p = Path.of(excelPathOrResource);
        if (Files.exists(p)) return Files.newInputStream(p);

        // 2) Recurso en classpath (e.g. /nomb.xls)
        String res = excelPathOrResource.startsWith("/") ? excelPathOrResource : "/" + excelPathOrResource;
        return t9new_Ws45FormExcell.class.getResourceAsStream(res);
    }

    private static String cellAsString(Cell c) {
        if (c == null) return "";
        if (c.getCellType() == CellType.STRING) return c.getStringCellValue();
        if (c.getCellType() == CellType.NUMERIC) {
            double d = c.getNumericCellValue();
            long l = (long) d;
            if (Math.abs(d - l) < 1e-9) return Long.toString(l);
            return Double.toString(d);
        }
        if (c.getCellType() == CellType.BOOLEAN) return Boolean.toString(c.getBooleanCellValue());
        if (c.getCellType() == CellType.FORMULA) {
            try {
                return c.getStringCellValue();
            } catch (Exception ignore) {
                try {
                    return Double.toString(c.getNumericCellValue());
                } catch (Exception ignore2) {
                    return "";
                }
            }
        }
        return "";
    }

    // ===================== MERGE DOCS =====================

    /**
     * Soporta:
     *  - nodeName: [ {...doc...}, {...} ]
     *  - nodeName: { "docs": [ {...}, {...} ] }
     */
    private static int mergeDocsArrayOrDocsObject(ObjectMapper mapper,
                                                 ObjectNode src,
                                                 ObjectNode dst,
                                                 String nodeName,
                                                 Stats st) {

        JsonNode srcNode = src.get(nodeName);
        if (srcNode == null || srcNode.isNull()) return 0;

        ArrayNode srcDocs = extractDocsArray(srcNode);
        if (srcDocs == null || srcDocs.isEmpty()) return 0;

        JsonNode dstNode = dst.get(nodeName);
        if (dstNode == null || dstNode.isNull()) {
            dst.set(nodeName, srcNode.deepCopy());
            return srcDocs.size();
        }

        ArrayNode dstDocs = extractDocsArray(dstNode);
        if (dstDocs == null) {
            // formato inesperado -> reemplazo seguro
            dst.set(nodeName, srcNode.deepCopy());
            return srcDocs.size();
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

    // ===================== HELPERS =====================

    private static String text(JsonNode n) {
        if (n == null || n.isNull()) return "";
        return n.asText("");
    }

    private static void printStats(Args a, Stats st) {
        System.out.println("=== t9new_Ws45FormExcell STATS ===");
        System.out.println("excel: " + a.excelPath);
        System.out.println("dst_in:  " + a.dstInPath);
        System.out.println("dst_out: " + a.dstOutPath);
        System.out.println("src:   " + a.srcPath);
        System.out.println();
        System.out.println("Sizes:");
        System.out.println("  dst_in_size        = " + st.dstInSize);
        System.out.println("  src_in_size        = " + st.srcInSize);
        System.out.println("  dst_out_size       = " + st.dstOutSize);
        System.out.println();
        System.out.println("Excel pairs (nid->match) used (match!=0):");
        System.out.println("  excel_pairs        = " + st.excelPairs);
        System.out.println("  mapped_applied     = " + st.mappedRowsApplied);
        System.out.println("  excel_src_missing  = " + st.excelSrcMissing);
        System.out.println("  excel_dst_missing  = " + st.excelDstMissing);
        System.out.println();
        System.out.println("Docs merged:");
        System.out.println("  monitoring_added   = " + st.monitoringDocsAdded);
        System.out.println("  call_added         = " + st.callDocsAdded);
        System.out.println();
        System.out.println("Source transfer:");
        System.out.println("  src_consumed       = " + st.srcConsumed);
        System.out.println("  src_appended_whole = " + st.srcAppendedWhole);
        System.out.println("===============================");
    }

    // ===================== ARGS + STATS =====================

    private static class Args {
        String excelPath;
        String dstInPath;
        String srcPath;
        String dstOutPath;

        static Args parse(String[] args) {
            Args a = new Args();

            // 4 args: <excel> <dst_in> <src_in> <dst_out>
            if (args.length == 4) {
                a.excelPath = args[0];
                a.dstInPath = args[1];
                a.srcPath = args[2];
                a.dstOutPath = args[3];
                return a;
            }

            // 3 args: <dst_in> <src_in> <dst_out>  (excel por defecto en resources)
            if (args.length == 3) {
                a.excelPath = "/nomb.xls";
                a.dstInPath = args[0];
                a.srcPath = args[1];
                a.dstOutPath = args[2];
                return a;
            }

            // 2 args: compatibilidad (sobreescribe dst_in). Equivale a dst_out = dst_in
            if (args.length == 2) {
                a.excelPath = "/nomb.xls";
                a.dstInPath = args[0];
                a.srcPath = args[1];
                a.dstOutPath = args[0];
                return a;
            }

            throw new IllegalArgumentException(     "Uso:" +
                    "  <ruta_excel> <archivo_destino_in.json> <archivo_origen.json> <archivo_destino_out.json>" +
                    "  o: <archivo_destino_in.json> <archivo_origen.json> <archivo_destino_out.json>   (usa /nomb.xls en resources)" +
                    "  o: <archivo_destino_in.json> <archivo_origen.json>   (compatibilidad; sobrescribe destino_in)"            );
        }
    }


    private static class Stats {
        int dstInSize;
        int srcInSize;
        int dstOutSize;

        int excelPairs;
        int mappedRowsApplied;
        int excelSrcMissing;
        int excelDstMissing;

        int monitoringDocsAdded;
        int callDocsAdded;

        int srcConsumed;
        int srcAppendedWhole;
    }
}
