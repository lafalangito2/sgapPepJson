package pepjson;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Actualiza el campo "field_taxo_estado" en todos los elementos del JSON.
 *
 * Cambia SIEMPRE a:
 *  "field_taxo_estado" : [ {
 *    "parent" : [ { "status" : "Proceso selectivo finalizado" } ],
 *    "status" : "Cierre"
 *  } ]
 *
 * Acepta como raíz un array (lo más habitual) u objeto.
 */
public final class t14_TaxoEstadoUpdater {

    private static final String FINALIZADO = "Proceso selectivo finalizado";
    private static final String CIERRE = "Cierre";

    private final ObjectMapper mapper;

    public t14_TaxoEstadoUpdater() {
        this.mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    }

    /** Recibe un JSON como String y devuelve el JSON actualizado como String. */
    public String update(String inputJson) {
        try {
            JsonNode root = mapper.readTree(inputJson);

            if (root == null || root.isNull()) {
                throw new IllegalArgumentException("El JSON de entrada es nulo/vacío.");
            }

            if (root.isArray()) {
                ArrayNode arr = (ArrayNode) root;
                for (JsonNode node : arr) {
                    if (node != null && node.isObject()) {
                        overwriteFieldTaxoEstado((ObjectNode) node);
                    }
                }
                return mapper.writeValueAsString(arr);
            }

            if (root.isObject()) {
                ObjectNode obj = (ObjectNode) root;
                overwriteFieldTaxoEstado(obj);
                return mapper.writeValueAsString(obj);
            }

            throw new IllegalArgumentException("El JSON raíz debe ser un array o un objeto.");

        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("JSON inválido: " + e.getMessage(), e);
        }
    }

    /** Sobrescribe field_taxo_estado con la estructura fija solicitada. */
    private void overwriteFieldTaxoEstado(ObjectNode target) {
        ArrayNode fieldTaxoEstado = mapper.createArrayNode();

        ObjectNode estadoItem = mapper.createObjectNode();
        estadoItem.put("status", CIERRE);

        ArrayNode parentArr = mapper.createArrayNode();
        ObjectNode parentObj = mapper.createObjectNode();
        parentObj.put("status", FINALIZADO);
        parentArr.add(parentObj);

        estadoItem.set("parent", parentArr);
        fieldTaxoEstado.add(estadoItem);

        target.set("field_taxo_estado", fieldTaxoEstado);
    }

    /** Demo: lee un JSON de ejemplo y lo imprime actualizado. */
    public static void main(String[] args) {
        String input = """
        [
          { "nid": "1", "field_taxo_estado": [ { "parent": [ { "status": "" } ], "status": "" } ] },
          { "nid": "2" }
        ]
        """;

        t14_TaxoEstadoUpdater updater = new t14_TaxoEstadoUpdater();
        String output = updater.update(input);
        System.out.println(output);
    }
}
