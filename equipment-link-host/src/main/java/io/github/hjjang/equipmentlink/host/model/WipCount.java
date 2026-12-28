package io.github.hjjang.equipmentlink.host.model;

/**
 * 스텝별로 쌓여 있는 물량.
 *
 * <p>어디가 막혀 있는지를 한눈에 보려는 것이다. 기다리는 수와 돌고 있는 수를 나눠 세면,
 * 장비가 모자라 밀린 것인지 그저 오래 걸리는 공정인지가 갈린다.
 *
 * @author hjjang
 */
public record WipCount(int stepNo, String stepName, int waiting, int running) {
}
