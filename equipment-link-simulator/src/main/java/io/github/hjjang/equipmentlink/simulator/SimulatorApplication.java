package io.github.hjjang.equipmentlink.simulator;

import io.github.hjjang.equipmentlink.gem.GemIdentity;
import io.github.hjjang.equipmentlink.hsms.HsmsPassiveEndpoint;
import io.github.hjjang.equipmentlink.hsms.HsmsTimers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 가상 장비를 한 대 세운다.
 *
 * <p>설정은 환경 변수로 받는다. 같은 꾸러미로 모델과 챔버 구성이 다른 장비를 여러 대 띄우기 위해서다.
 *
 * <table border="1">
 *   <caption>환경 변수</caption>
 *   <tr><th>이름</th><th>기본값</th><th>뜻</th></tr>
 *   <tr><td>EQUIPMENT_PORT</td><td>5000</td><td>호스트가 붙어 올 자리</td></tr>
 *   <tr><td>EQUIPMENT_MODEL</td><td>ETCH-200</td><td>모델명(MDLN)</td></tr>
 *   <tr><td>EQUIPMENT_REVISION</td><td>1.4.2</td><td>소프트웨어 판번호(SOFTREV)</td></tr>
 *   <tr><td>EQUIPMENT_CHAMBERS</td><td>CH1,CH2</td><td>챔버 이름</td></tr>
 *   <tr><td>EQUIPMENT_RECIPES</td><td>RECIPE-A:20,RECIPE-B:35</td><td>레시피 이름과 걸리는 초</td></tr>
 * </table>
 *
 * @author hjjang
 */
public final class SimulatorApplication {

    private SimulatorApplication(){
    }

    public static void main(String[] args) throws InterruptedException {
        int port = Integer.parseInt(setting("EQUIPMENT_PORT", "5000"));
        GemIdentity identity = new GemIdentity(setting("EQUIPMENT_MODEL", "ETCH-200"),
                setting("EQUIPMENT_REVISION", "1.4.2"));
        List<String> chambers = Arrays.asList(setting("EQUIPMENT_CHAMBERS", "CH1,CH2").split(","));

        HsmsPassiveEndpoint endpoint = new HsmsPassiveEndpoint(port, 1, HsmsTimers.defaults());
        VirtualEquipment equipment = VirtualEquipment.listenOn(endpoint, identity, chambers);
        recipes(setting("EQUIPMENT_RECIPES", "RECIPE-A:20,RECIPE-B:35")).forEach(equipment::loadRecipe);

        System.out.printf("%s %s 가 %d 번 자리에서 호스트를 기다린다. 챔버=%s%n",
                identity.modelName(), identity.softwareRevision(), endpoint.port(), chambers);
        Runtime.getRuntime().addShutdownHook(new Thread(equipment::close));
        // 받아들이는 일은 다른 갈래에서 돌아간다. 여기서는 멈추지 않고 기다리기만 하면 된다.
        Thread.currentThread().join();
    }

    private static List<ProcessRecipe> recipes(String declared){
        List<ProcessRecipe> loaded = new ArrayList<>();
        for (String entry : declared.split(",")) {
            String[] parts = entry.split(":");
            loaded.add(new ProcessRecipe(parts[0].trim(), Duration.ofSeconds(Long.parseLong(parts[1].trim()))));
        }
        return loaded;
    }

    private static String setting(String name, String fallback){
        String given = System.getenv(name);
        return given == null || given.isBlank() ? fallback : given;
    }
}
