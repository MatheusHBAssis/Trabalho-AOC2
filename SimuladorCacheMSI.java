import java.io.BufferedReader;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class SimuladorCacheMSI {

    // Estrutura para representar cada linha da cache
    static class CacheLine {
        char state = 'I'; // 'I' = Invalid, 'S' = Shared, 'M' = Modified
        int tag = -1;
    }

    // Método auxiliar para formatar a lista de cores que possuem a cópia
    public static String formatCores(List<Integer> list) {
        if (list.size() == 1) return String.valueOf(list.get(0));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            sb.append(list.get(i));
            if (i < list.size() - 2) {
                sb.append(", ");
            } else if (i == list.size() - 2) {
                sb.append(" E ");
            }
        }
        return sb.toString();
    }

    public static void main(String[] args) {
        // Inicialização do sistema de caches (4 cores, 256 linhas por cache)
        CacheLine[][] caches = new CacheLine[4][256];
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 256; j++) {
                caches[i][j] = new CacheLine();
            }
        }

        // Variáveis para estatísticas
        int[] readAccesses = new int[4];
        int[] readMisses = new int[4];
        int[] writeAccesses = new int[4];
        int[] writeMisses = new int[4];
        int forcedInvalidations = 0;
        int writeBacks = 0;

        try (BufferedReader br = new BufferedReader(new FileReader("TRACE.txt"));
             PrintWriter writer = new PrintWriter(new FileWriter("SAIDA.txt"))) {
             
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                
                String[] parts = line.split("\\s+");
                if (parts.length < 4) continue;
                
                int coreId = Integer.parseInt(parts[1]);
                String op = parts[2];
                String addrStr = parts[3];
                
                // Conversão de endereço Hexadecimal (16 bits)
                int addr = Integer.parseInt(addrStr.substring(2), 16);

                // Cálculo do Índice (8 bits) e da Tag (4 bits) a partir do endereço de 16 bits
                int index = (addr >> 4) & 0xFF;
                int tag = (addr >> 12) & 0xF;

                writer.printf("CORE %d %-5s %s\n", coreId, op, addrStr);
                writer.printf("REQUISIÇÃO DE PROCESSADOR: %s no endereço %s\n", op.equals("READ") ? "PrRd" : "PrWr", addrStr);
                writer.printf("LINHA MAPEADA: 0x%02x\n", index);
                writer.printf("TAG: 0x%x\n", tag);

                // Verificar Hit ou Miss na cache local
                boolean hit = false;
                if (caches[coreId][index].tag == tag && caches[coreId][index].state != 'I') {
                    hit = true;
                }

                // Atualizar estatísticas de acesso e miss
                if (op.equals("READ")) {
                    readAccesses[coreId]++;
                    if (!hit) readMisses[coreId]++;
                } else if (op.equals("WRITE")) {
                    writeAccesses[coreId]++;
                    if (!hit) writeMisses[coreId]++;
                }

                writer.printf("EVENTO NA CACHE: %s de %s\n", hit ? "HIT" : "MISS", op.equals("READ") ? "LEITURA" : "ESCRITA");

                // Identificar e gerir os pedidos no barramento
                String busReq = "NENHUMA";
                if (op.equals("READ") && !hit) {
                    busReq = "BusRd";
                } else if (op.equals("WRITE")) {
                    if (!hit) {
                        busReq = "BusRdWr"; // Miss de escrita exige bloco exclusivo
                    } else if (caches[coreId][index].state == 'S') {
                        busReq = "BusWr"; // Upgrade de estado (S para M)
                    }
                }

                // Guardar estados antes das transições para verificar alterações mais tarde
                char[] oldStates = new char[4];
                for (int i = 0; i < 4; i++) {
                    oldStates[i] = caches[i][index].state;
                }

                // Verificar que outras caches possuem o mesmo bloco
                List<Integer> coresWithM = new ArrayList<>();
                List<Integer> coresWithS = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    if (i == coreId) continue;
                    if (caches[i][index].tag == tag && caches[i][index].state != 'I') {
                        if (caches[i][index].state == 'M') coresWithM.add(i);
                        if (caches[i][index].state == 'S') coresWithS.add(i);
                    }
                }

                // Lógica para Write-Backs devido à substituição (eviction) de um bloco local modificado
                if (!hit && caches[coreId][index].state == 'M') {
                    writeBacks++;
                }

                if (!busReq.equals("NENHUMA")) {
                    writer.printf("REQUISIÇÃO DE BARRAMENTO: %s\n", busReq);
                    
                    if (!coresWithM.isEmpty()) {
                        writer.printf("CÓPIA PRESENTE NA(S) CACHE(S) DO(S) CORE(S) %d NO ESTADO M\n", coresWithM.get(0));
                    } else if (!coresWithS.isEmpty()) {
                        writer.printf("CÓPIA PRESENTE NA(S) CACHE(S) DO(S) CORE(S) %s NO ESTADO S\n", formatCores(coresWithS));
                    } else {
                        writer.println("NENHUMA CÓPIA VÁLIDA PRESENTE");
                    }

                    // Impressão da leitura do bloco
                    if (!hit) {
                        if (!coresWithM.isEmpty()) {
                            writer.printf("BLOCO LIDO DA LINHA 0x%02x DA CACHE DO CORE %d PARA A LINHA 0x%02x DA CACHE DO CORE %d\n", index, coresWithM.get(0), index, coreId);
                            writer.println("MEMÓRIA RAM ATUALIZADA (WRITE-BACK)");
                            writeBacks++; // Atualização de memória devido a um snoop (outra cache tinha no estado M)
                        } else {
                            writer.printf("BLOCO LIDO DA MEMÓRIA PARA A LINHA 0x%02x DA CACHE DO CORE %d\n", index, coreId);
                        }
                    }
                }

                // Contagem de Invalidações Forçadas
                if (op.equals("WRITE")) {
                    forcedInvalidations += coresWithM.size() + coresWithS.size();
                }

                // Processar a máquina de estados do MSI
                if (op.equals("READ")) {
                    if (!hit) {
                        caches[coreId][index].state = 'S';
                        caches[coreId][index].tag = tag;
                        if (!coresWithM.isEmpty()) {
                            caches[coresWithM.get(0)][index].state = 'S';
                        }
                    }
                } else if (op.equals("WRITE")) {
                    caches[coreId][index].state = 'M';
                    caches[coreId][index].tag = tag;
                    if (!coresWithM.isEmpty()) {
                        caches[coresWithM.get(0)][index].state = 'I';
                    }
                    for (int c : coresWithS) {
                        caches[c][index].state = 'I';
                    }
                }

                // Identificar e imprimir todas as alterações ocorridas
                for (int i = 0; i < 4; i++) {
                    boolean localMissUpdate = (i == coreId) && !hit;
                    boolean otherInvalidateUpdate = (i != coreId) && (caches[i][index].state != oldStates[i]);
                    boolean upgradeUpdate = (i == coreId) && hit && op.equals("WRITE") && oldStates[i] == 'S';
                    
                    if (localMissUpdate || otherInvalidateUpdate || upgradeUpdate) {
                        writer.printf("ESTADO DA LINHA 0x%02x DA CACHE DO CORE %d ATUALIZADO PARA %c\n", index, i, caches[i][index].state);
                    }
                }
                writer.println();
            }

            // Escrever as estatísticas finais no ficheiro
            writer.println("--------------------------------------------------");
            writer.println("ESTATÍSTICAS FINAIS:");
            writer.println("--------------------------------------------------");
            
            for (int i = 0; i < 4; i++) {
                double readErrorRate = readAccesses[i] > 0 ? ((double) readMisses[i] / readAccesses[i]) * 100 : 0.0;
                double writeErrorRate = writeAccesses[i] > 0 ? ((double) writeMisses[i] / writeAccesses[i]) * 100 : 0.0;
                
                writer.printf("CORE %d - Taxa de erros de leitura: %.2f%% (%d misses / %d acessos)\n", 
                              i, readErrorRate, readMisses[i], readAccesses[i]);
                writer.printf("CORE %d - Taxa de erros de escrita: %.2f%% (%d misses / %d acessos)\n", 
                              i, writeErrorRate, writeMisses[i], writeAccesses[i]);
            }
            
            writer.println();
            writer.printf("NÚMERO DE INVALIDAÇÕES FORÇADAS: %d\n", forcedInvalidations);
            writer.printf("NÚMERO DE OPERAÇÕES DE WRITE-BACK: %d\n", writeBacks);

            System.out.println("Simulação concluída com sucesso! Verifique o ficheiro 'SAIDA.txt'.");

        } catch (IOException e) {
            System.err.println("Erro ao processar ficheiros: " + e.getMessage());
        }
    }
}