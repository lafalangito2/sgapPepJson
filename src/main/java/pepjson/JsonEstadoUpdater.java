package pepjson;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.usermodel.WorkbookFactory;

import java.io.InputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.*;

public class JsonEstadoUpdater {

    private static final String SHEET_NAME = "abiertos";
    private static final String NID_COLUMN_NAME = "nid";

    private static final String FIELD_NID = "nid";
    private static final String FIELD_TITLE = "title";
    private static final String FIELD_URI = "uri";
    private static final String FIELD_MONITORING = "monitoring";

    private static final String FIELD_TAXO_ESTADO = "field_taxo_estado";
    private static final String FIELD_PARENT = "parent";
    private static final String FIELD_STATUS = "status";

    private static final String DEFAULT_PARENT_STATUS = "Proceso selectivo en curso";

    private static final String NOT_IN_EXCEL_PARENT_STATUS = "Proceso selectivo finalizado";
    private static final String NOT_IN_EXCEL_STATUS = "Cierre";

    private final ObjectMapper mapper;

    public JsonEstadoUpdater() {
        this.mapper = new ObjectMapper();
        this.mapper.enable(SerializationFeature.INDENT_OUTPUT);
        this.mapper.configure(JsonGenerator.Feature.ESCAPE_NON_ASCII, false);
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("Uso: java pepjson.JsonEstadoUpdater <excel> <json> [status] [parentStatus]");
            System.out.println("  - status: si \"\" no modifica field_taxo_estado.status para NIDs incluidos");
            System.out.println("  - parentStatus: si \"\" no modifica field_taxo_estado.parent[0].status para NIDs incluidos");
            System.out.println("  - parentStatus: si se omite => default \"" + DEFAULT_PARENT_STATUS + "\"");
            return;
        }
        Path excel = Path.of(args[0]);
        Path json = Path.of(args[1]);
        String status = (args.length >= 3) ? args[2] : "";
        String parentStatus = (args.length >= 4) ? args[3] : null;

        new JsonEstadoUpdater().update(excel, json, status, parentStatus);
    }

    public void update(Path excelPath, Path jsonPath, String status, String parentStatus) throws Exception {
        if (parentStatus == null) parentStatus = DEFAULT_PARENT_STATUS;

        Stats stats = new Stats();
        Set<String> nidsInExcel = readNidsFromExcel(excelPath, stats);

        JsonNode root = mapper.readTree(Files.newBufferedReader(jsonPath, StandardCharsets.UTF_8));

        removeByTitleEverywhere(root, stats);
        traverseAndProcess(root, nidsInExcel, status, parentStatus, stats);

        try (Writer w = Files.newBufferedWriter(jsonPath, StandardCharsets.UTF_8)) {
            mapper.writeValue(w, root);
        }

        printStats(stats);
    }

    // ---------- Estadísticas ----------

    private static class Stats {
        long nidsReadFromExcel = 0;

        long objectsWithNidFound = 0;
        long nidInExcel = 0;
        long nidNotInExcel = 0;

        long estadoChangedIncluded = 0;
        long estadoChangedNotIncluded = 0;

        long removedByTitleRule = 0;

        // Monitoring dedupe
        long documentsWithMonitoring = 0;
        long monitoringArraysModified = 0;
        long monitoringItemsBefore = 0;
        long monitoringItemsAfter = 0;

        long monitoringDuplicatesRemoved = 0;          // items duplicados eliminados
        long monitoringDuplicateDocumentsRemoved = 0;  // alias explícito: "documentos duplicados eliminados"
        long monitoringDocumentsWithDuplicates = 0;    // docs que tenían al menos 1 duplicado

        long monitoringItemsMissingTitle = 0;
        long monitoringItemsMissingUri = 0;

        // Estructuras creadas
        long createdTaxoArray = 0;
        long createdTaxo0Object = 0;
        long createdParentArray = 0;
        long createdParent0Object = 0;
    }

    private void printStats(Stats s) {
        System.out.println("\n================== JsonEstadoUpdater STATS ==================");
        System.out.println("NIDs leídos del Excel: " + s.nidsReadFromExcel);

        System.out.println("\n--- Objetos con nid ---");
        System.out.println("Objetos con 'nid' encontrados en JSON: " + s.objectsWithNidFound);
        System.out.println("  - NID en Excel: " + s.nidInExcel);
        System.out.println("  - NID NO en Excel: " + s.nidNotInExcel);

        System.out.println("\n--- field_taxo_estado ---");
        System.out.println("Cambios en NIDs incluidos (según status/parentStatus): " + s.estadoChangedIncluded);
        System.out.println("Cambios en NIDs NO incluidos (forzado a finalizado/cierre): " + s.estadoChangedNotIncluded);

        System.out.println("\n--- Eliminaciones por title (Finalizada + gestión/gestion + IAAP) ---");
        System.out.println("Elementos eliminados (objeto completo de arrays): " + s.removedByTitleRule);

        System.out.println("\n--- Dedupe monitoring (por title+uri) ---");
        System.out.println("Documentos con array 'monitoring': " + s.documentsWithMonitoring);
        System.out.println("Arrays 'monitoring' modificados: " + s.monitoringArraysModified);
        System.out.println("Documentos que tenían duplicados: " + s.monitoringDocumentsWithDuplicates);

        System.out.println("Items monitoring antes: " + s.monitoringItemsBefore);
        System.out.println("Items monitoring después: " + s.monitoringItemsAfter);

        System.out.println("Duplicados eliminados (items): " + s.monitoringDuplicatesRemoved);
        System.out.println("Documentos duplicados eliminados: " + s.monitoringDuplicateDocumentsRemoved);

        System.out.println("Items monitoring sin title: " + s.monitoringItemsMissingTitle);
        System.out.println("Items monitoring sin uri: " + s.monitoringItemsMissingUri);

        System.out.println("\n--- Estructuras creadas ---");
        System.out.println("Creado field_taxo_estado[]: " + s.createdTaxoArray);
        System.out.println("Creado field_taxo_estado[0]{}: " + s.createdTaxo0Object);
        System.out.println("Creado parent[]: " + s.createdParentArray);
        System.out.println("Creado parent[0]{}: " + s.createdParent0Object);

        System.out.println("============================================================\n");
    }

    // ---------- Excel ----------

    private Set<String> readNidsFromExcel(Path excelPath, Stats stats) throws Exception {
        Set<String> nids = new HashSet<>();
        try (InputStream in = Files.newInputStream(excelPath);
             Workbook wb = WorkbookFactory.create(in)) {

            Sheet sheet = wb.getSheet(SHEET_NAME);
            if (sheet == null) {
                throw new IllegalArgumentException("No existe la pestaña '" + SHEET_NAME + "' en el Excel.");
            }

            Iterator<Row> rowIt = sheet.rowIterator();
            if (!rowIt.hasNext()) return nids;

            Row header = rowIt.next();
            int nidCol = findColumnIndex(header, NID_COLUMN_NAME);
            if (nidCol < 0) {
                throw new IllegalArgumentException("No se encontró la columna '" + NID_COLUMN_NAME + "' en la hoja '" + SHEET_NAME + "'.");
            }

            DataFormatter formatter = new DataFormatter();
            while (rowIt.hasNext()) {
                Row r = rowIt.next();
                Cell c = r.getCell(nidCol);
                if (c == null) continue;

                String value = formatter.formatCellValue(c);
                if (value != null) {
                    value = value.trim();
                    if (!value.isEmpty()) nids.add(value);
                }
            }
        }
        stats.nidsReadFromExcel = nids.size();
        return nids;
    }

    private int findColumnIndex(Row header, String columnName) {
        for (Cell cell : header) {
            if (cell == null) continue;
            String v = cell.getStringCellValue();
            if (v != null && v.trim().equalsIgnoreCase(columnName)) {
                return cell.getColumnIndex();
            }
        }
        return -1;
    }

    // ---------- Eliminación por title ----------

    private void removeByTitleEverywhere(JsonNode node, Stats stats) {
        if (node == null) return;

        if (node.isArray()) {
            ArrayNode arr = (ArrayNode) node;

            for (int i = arr.size() - 1; i >= 0; i--) {
                JsonNode item = arr.get(i);

                if (item != null && item.isObject() && shouldDeleteByTitle((ObjectNode) item)) {
                    arr.remove(i);
                    stats.removedByTitleRule++;
                    continue;
                }

                removeByTitleEverywhere(item, stats);
            }
        } else if (node.isObject()) {
            ObjectNode obj = (ObjectNode) node;
            Iterator<String> it = obj.fieldNames();
            while (it.hasNext()) {
                String f = it.next();
                removeByTitleEverywhere(obj.get(f), stats);
            }
        }
    }

    private boolean shouldDeleteByTitle(ObjectNode obj) {
        JsonNode titleNode = obj.get(FIELD_TITLE);
        if (titleNode == null || titleNode.isNull()) return false;

        String title = titleNode.asText("");
        if (title.isEmpty()) return false;

        String norm = normalize(title);
        return norm.contains("finalizada") && norm.contains("gestion") && norm.contains("iaap");
    }

    private String normalize(String s) {
        String lower = s.toLowerCase();
        String n = Normalizer.normalize(lower, Normalizer.Form.NFD);
        return n.replaceAll("\\p{M}+", "");
    }

    // ---------- Recorrido principal ----------

    private void traverseAndProcess(JsonNode node,
                                    Set<String> nidsInExcel,
                                    String status,
                                    String parentStatus,
                                    Stats stats) {
        if (node == null) return;

        if (node.isObject()) {
            ObjectNode obj = (ObjectNode) node;

            JsonNode nidNode = obj.get(FIELD_NID);
            if (nidNode != null && !nidNode.isNull()) {
                stats.objectsWithNidFound++;

                String nidValue = nidNode.asText().trim();
                boolean inExcel = nidsInExcel.contains(nidValue);

                if (inExcel) {
                    stats.nidInExcel++;
                    if (updateFieldTaxoEstadoIncluded(obj, status, parentStatus, stats)) {
                        stats.estadoChangedIncluded++;
                    }
                } else {
                    stats.nidNotInExcel++;
                    if (forceFieldTaxoEstadoNotIncluded(obj, stats)) {
                        stats.estadoChangedNotIncluded++;
                    }
                }

                dedupeMonitoring(obj, stats);
            }

            Iterator<String> fieldNames = obj.fieldNames();
            while (fieldNames.hasNext()) {
                String f = fieldNames.next();
                traverseAndProcess(obj.get(f), nidsInExcel, status, parentStatus, stats);
            }

        } else if (node.isArray()) {
            ArrayNode arr = (ArrayNode) node;
            for (JsonNode item : arr) {
                traverseAndProcess(item, nidsInExcel, status, parentStatus, stats);
            }
        }
    }

    private void dedupeMonitoring(ObjectNode document, Stats stats) {
        JsonNode monNode = document.get(FIELD_MONITORING);
        if (monNode == null || !monNode.isArray()) return;

        stats.documentsWithMonitoring++;

        ArrayNode monArr = (ArrayNode) monNode;
        int before = monArr.size();
        stats.monitoringItemsBefore += before;

        Set<String> seen = new HashSet<>();
        boolean modified = false;
        long removedHere = 0;

        for (int i = monArr.size() - 1; i >= 0; i--) {
            JsonNode item = monArr.get(i);
            if (item == null || !item.isObject()) continue;

            ObjectNode obj = (ObjectNode) item;

            String title = extractText(obj.get(FIELD_TITLE));
            String uri = extractText(obj.get(FIELD_URI));

            if (title == null || title.isBlank()) stats.monitoringItemsMissingTitle++;
            if (uri == null || uri.isBlank()) stats.monitoringItemsMissingUri++;

            if (title == null || title.isBlank() || uri == null || uri.isBlank()) {
                continue; // sin ambos datos no deduplicamos
            }

            String key = normalize(title) + "||" + uri.trim();

            if (!seen.add(key)) {
                monArr.remove(i);
                stats.monitoringDuplicatesRemoved++;
                removedHere++;
                modified = true;
            }
        }

        int after = monArr.size();
        stats.monitoringItemsAfter += after;

        if (modified) {
            stats.monitoringArraysModified++;
            stats.monitoringDocumentsWithDuplicates++;
        }

        // “documentos duplicados eliminados” (como pediste)
        stats.monitoringDuplicateDocumentsRemoved += removedHere;
    }

    private String extractText(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (n.isTextual()) return n.asText();
        return n.asText(null);
    }

    // ---------- Estados ----------

    private boolean updateFieldTaxoEstadoIncluded(ObjectNode obj, String status, String parentStatus, Stats stats) {
        boolean changed = false;

        ObjectNode taxo0 = ensureTaxo0(obj, stats);

        if (status != null && !status.isEmpty()) {
            String cur = taxo0.path(FIELD_STATUS).asText(null);
            if (!status.equals(cur)) {
                taxo0.put(FIELD_STATUS, status);
                changed = true;
            }
        }

        if (parentStatus != null && !parentStatus.isEmpty()) {
            ObjectNode parent0 = ensureParent0(taxo0, stats);
            String cur = parent0.path(FIELD_STATUS).asText(null);
            if (!parentStatus.equals(cur)) {
                parent0.put(FIELD_STATUS, parentStatus);
                changed = true;
            }
        }

        return changed;
    }

    private boolean forceFieldTaxoEstadoNotIncluded(ObjectNode obj, Stats stats) {
        ObjectNode taxo0 = ensureTaxo0(obj, stats);
        ObjectNode parent0 = ensureParent0(taxo0, stats);

        boolean changed = false;

        String curStatus = taxo0.path(FIELD_STATUS).asText(null);
        if (!NOT_IN_EXCEL_STATUS.equals(curStatus)) {
            taxo0.put(FIELD_STATUS, NOT_IN_EXCEL_STATUS);
            changed = true;
        }

        String curParent = parent0.path(FIELD_STATUS).asText(null);
        if (!NOT_IN_EXCEL_PARENT_STATUS.equals(curParent)) {
            parent0.put(FIELD_STATUS, NOT_IN_EXCEL_PARENT_STATUS);
            changed = true;
        }

        return changed;
    }

    private ObjectNode ensureTaxo0(ObjectNode obj, Stats stats) {
        JsonNode existingTaxo = obj.get(FIELD_TAXO_ESTADO);
        ArrayNode taxoArr;

        if (existingTaxo == null || !existingTaxo.isArray()) {
            taxoArr = mapper.createArrayNode();
            obj.set(FIELD_TAXO_ESTADO, taxoArr);
            stats.createdTaxoArray++;
        } else {
            taxoArr = (ArrayNode) existingTaxo;
        }

        ObjectNode taxo0;
        if (taxoArr.size() == 0 || !taxoArr.get(0).isObject()) {
            taxo0 = mapper.createObjectNode();
            if (taxoArr.size() == 0) taxoArr.add(taxo0);
            else taxoArr.set(0, taxo0);
            stats.createdTaxo0Object++;
        } else {
            taxo0 = (ObjectNode) taxoArr.get(0);
        }

        return taxo0;
    }

    private ObjectNode ensureParent0(ObjectNode taxo0, Stats stats) {
        JsonNode parentNode = taxo0.get(FIELD_PARENT);
        ArrayNode parentArr;

        if (parentNode == null || !parentNode.isArray()) {
            parentArr = mapper.createArrayNode();
            taxo0.set(FIELD_PARENT, parentArr);
            stats.createdParentArray++;
        } else {
            parentArr = (ArrayNode) parentNode;
        }

        ObjectNode parent0;
        if (parentArr.size() == 0 || !parentArr.get(0).isObject()) {
            parent0 = mapper.createObjectNode();
            if (parentArr.size() == 0) parentArr.add(parent0);
            else parentArr.set(0, parent0);
            stats.createdParent0Object++;
        } else {
            parent0 = (ObjectNode) parentArr.get(0);
        }

        return parent0;
    }
}