package pepjson;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

public class PipelineRunner {

    @FunctionalInterface
    interface MainInvoker {
        void invoke(String[] args) throws Exception;
    }

    // Base del proyecto (donde está src/main/java/pepjson)
    private static final Path PROJECT_ROOT = Paths.get("D:\\worksapceVSCODE\\pepjson");

    // Inputs en resources del proyecto
    private static final Path RESOURCES = PROJECT_ROOT.resolve(Paths.get("src", "main", "resources"));

    // Output fijo en D:\pepjson\output
    private static final Path OUTPUT = Paths.get("D:\\worksapceVSCODE\\pepjson\\output");

    public static void main(String[] args) {

        // Inputs
        Path indexJson = RESOURCES.resolve("index.json");
        Path datasetOpenDataJson = RESOURCES.resolve("dataset-opendata.json");
        Path procesosSelectivosUnificadoJson = RESOURCES.resolve("procesos_selectivos_unificado.json");

        // Excel mapping (por defecto en resources)
        Path excelNomb = RESOURCES.resolve("nomb.xlsx");

        // Outputs por pasos
        Path s1 = OUTPUT.resolve("s1_index_con_nid.json");
        Path s2 = OUTPUT.resolve("s2_dataset-opendata-transformado.json");
        Path s3 = OUTPUT.resolve("s3_dataset-opendata-transEvoMonitoring.json");
        Path s4 = OUTPUT.resolve("s4_dataset-opendata-transEvoMonitoringClean.json");
        Path s5 = OUTPUT.resolve("s5_dataset-opendata-transEvoMonitoringCleanAddCuerpoEsp.json");
        Path s6 = OUTPUT.resolve("s6_ws45_transformado.json");
        Path s7 = OUTPUT.resolve("s7.json");
        Path s8 = OUTPUT.resolve("s8_ws45_to_opendata.json");
        Path s8m = OUTPUT.resolve("s8m_matchInclude.json");
        Path s9 = OUTPUT.resolve("s9.json");
        Path secondRound = OUTPUT.resolve("secondRound.json");

        Path s9L = OUTPUT.resolve("s9L.json");
        Path secondRoundLABO = OUTPUT.resolve("secondRoundLABO.json");
        Path debugS9Labo = OUTPUT.resolve("debug_s9labo.json");

        // s10: copia de s9 para la ronda final (NO se pisa s9)
        Path s10 = OUTPUT.resolve("s10_s9_con_estado_actualizado.json");

        Path s11 = OUTPUT.resolve("s11.json");
        Path monitoringS13Debug = OUTPUT.resolve("monitoring_S13_DEBUG.json");
        Path s13 = OUTPUT.resolve("s13_dataset_opendata_transIMPORTAR.json");

        // Pipeline
        run("t1_AddNidFromKey",
                new String[]{
                        "--debug",
                        indexJson.toString(),
                        s1.toString(),
                        "\n === AÑADIENDO NID AL ARCHIVO DEL IAAP === \n"
                },
                t1_AddNidFromKey::main);

        run("t2_ProcesosSelectivosOepTransformer",
                new String[]{
                        "--debug",
                        datasetOpenDataJson.toString(),
                        s2.toString(),
                        "\n === TRANSFORMANDO ARCHIVO FUENTES ABIERTAS OEPs === \n"
                },
                t2_ProcesosSelectivosOepTransformer::main);

        run("t3_ReplaceMonitoringFromIndex",
                new String[]{
                        "--debug",
                        s2.toString(),
                        s1.toString(),
                        s3.toString(),
                        "\n === AÑADIENDO A FUENTES ABIERTAS EL MONITORING DEL IAAP === \n"
                },
                t3_ReplaceMonitoringFromIndex::main);

        run("t4_DatasetStatusCleaner",
                new String[]{
                        //"--debug",
                        s3.toString(),
                        s4.toString(),
                        "\n === ACTUALIZANDO EL ESTADO DEL ARCHIVO DE FUENTES ABIERTAS === \n"
                },
                t4_DatasetStatusCleaner::main);

        run("t5_DatasetCuerpoEspecialidadAdder",
                new String[]{
                        //  "--debug",
                        s4.toString(),
                        s5.toString(),
                        "\n === AÑADIMOS CUERPO Y ESPECIALIDAD AL JSON Y LAS OEPS EN ARRAY === \n"
                },
                t5_DatasetCuerpoEspecialidadAdder::main);

        run("t6_ProcesosSelectivosUnificadoTransformer",
                new String[]{
                        //   "--debug",
                        procesosSelectivosUnificadoJson.toString(),
                        s6.toString(),
                        "\n === INCORPORAMOS DATOS WS45 Y CONVOCATORIA === \n"
                },
                t6_ProcesosSelectivosUnificadoTransformer::main);

        run("t7_OepYearsMismatchExtractor",
                new String[]{
                        //    "--debug",
                        s6.toString(),
                        s7.toString()
                },
                t7_OepYearsMismatchExtractor::main);

        run("t8_ws45tojsonParaAdd",
                new String[]{
                        "--debug",
                        s6.toString(),
                        s8.toString()
                },
                t8_ws45tojsonParaAdd::main);

        // --- NUEVO PASO: t9new_Ws45FormExcell ---
        // Nota: esta clase escribe SOBRE el archivo destino. Para conservar s5 intacto,
        // copiamos s5 -> s9 y ejecutamos la anexión sobre s9.
        run("prep_copy_s5_to_s9",
                new String[]{s5.toString(), s9.toString()},
                a -> {
                    Files.createDirectories(s9.getParent());
                    Files.copy(s5, s9, StandardCopyOption.REPLACE_EXISTING);
                });

        run("t9new_Ws45FormExcell",
                new String[]{
                        excelNomb.toString(), // excell
                        s5.toString(),        // destino - match
                        s8.toString(),        // origen - nifd
                        s9.toString()         // salida
                },
                t9new_Ws45FormExcell::main);

        // ============================================================
        // PASO FINAL: s9 -> s10, y JsonEstadoUpdater SOBRE s10
        // ============================================================

        // Copiamos s9 -> s10 para no pisar s9
        run("prep_copy_s9_to_s10",
                new String[]{s9.toString(), s10.toString()},
                a -> {
                    Files.createDirectories(s10.getParent());
                    Files.copy(s9, s10, StandardCopyOption.REPLACE_EXISTING);
                });

        // Configura aquí los valores que quieres aplicar:
        String status = "";       // si "" => NO modifica
        String parentStatus = ""; // si "" => NO modifica; si null => default

        run("JsonEstadoUpdater",
                new String[]{
                        excelNomb.toString(), // Excel con hoja "abiertos" y col "nid"
                        s10.toString(),       // JSON a modificar (se sobrescribe)
                        status,
                        parentStatus
                },
                JsonEstadoUpdater::main);




                
        System.out.println("\nPipeline terminado OK.");
    }

    private static void run(String stepName, String[] stepArgs, MainInvoker invoker) {
        System.out.println("\n====================================");
        System.out.println("➡ Ejecutando " + stepName);
        System.out.println("Args:");
        for (String a : stepArgs) System.out.println("  " + a);

        long t0 = System.currentTimeMillis();
        try {
            invoker.invoke(stepArgs);
        } catch (Throwable t) {
            System.err.println("❌ Falló el paso " + stepName);
            t.printStackTrace();
            System.exit(1);
        }
        long t1 = System.currentTimeMillis();
        System.out.println(stepName + " OK (" + (t1 - t0) + " ms)");
    }
}