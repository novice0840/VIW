package dev.viw.server

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

/**
 * VIW 멀티플레이 서버의 시작점
 *
 * @SpringBootApplication이 붙은 클래스의 패키지(dev.viw.server)와 그 하위 패키지를 훑어
 * @Component·@Configuration 등이 붙은 클래스를 찾아 등록한다.
 */
@SpringBootApplication
class ServerApplication

fun main(args: Array<String>) {
    runApplication<ServerApplication>(*args)
}
