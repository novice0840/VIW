package dev.viw.server

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.mysql.MySQLContainer

/**
 * 스프링 테스트가 쓸 MySQL을 Docker 컨테이너로 띄우는 설정. @Import로 가져다 쓴다
 *
 * @ServiceConnection: 컨테이너가 뜬 뒤 주소, 포트, 계정을 읽어 DataSource 설정으로 넣는다.
 * spring.datasource.url을 테스트마다 적지 않아도 된다 — 개발용 compose.yaml과 같은 원리다.
 * 컨테이너는 스프링 컨텍스트가 만들어질 때 뜨고 닫힐 때 멈춘다. 같은 설정의 테스트는 컨텍스트를 재사용하므로
 * 컨테이너도 함께 재사용된다.
 *
 * Docker가 없으면 이 설정을 쓰는 테스트는 실패한다 (건너뛰지 않는다). 개발 PC에는 Docker가 필요하다.
 */
@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

    // 개발용 compose.yaml과 같은 이미지를 쓴다. 테스트와 개발의 MySQL 버전이 다르면 한쪽에서만 되는 SQL이 생긴다.
    @Bean
    @ServiceConnection
    fun mysql() = MySQLContainer("mysql:8.4")
}
