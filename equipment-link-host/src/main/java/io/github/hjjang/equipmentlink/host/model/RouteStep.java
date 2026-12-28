package io.github.hjjang.equipmentlink.host.model;

/**
 * 공정 흐름의 한 칸. 이 칸에서 걸어야 할 레시피가 함께 적혀 있다.
 *
 * @author hjjang
 */
public record RouteStep(String routeId, int stepNo, String stepName, String recipeId) {
}
