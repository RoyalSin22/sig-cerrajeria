package com.cerrajeria.sig.integration;

import com.cerrajeria.sig.asistente.ClaudeClient;
import com.cerrajeria.sig.asistente.dto.ComandoInterpretado;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Una venta pedida al asistente pasa por la caja, el stock y el Kardex igual
 * que una hecha en pantalla. Solo se simula Claude; lo demas es real.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@DisplayName("Integración: ventas desde el asistente")
class AsistenteIntegrationTest {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("sig_cerrajeria_test")
        .withUsername("test")
        .withPassword("test");

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @MockitoBean private ClaudeClient claudeClient;

    private String token;

    private JsonNode llamar(MockHttpServletRequestBuilder req, String body) throws Exception {
        if (token != null) req.header("Authorization", token);
        if (body != null) req.contentType(MediaType.APPLICATION_JSON).content(body);
        return objectMapper.readTree(mockMvc.perform(req).andExpect(status().is2xxSuccessful())
            .andReturn().getResponse().getContentAsString());
    }

    private String venderPorAsistente(int cantidad) throws Exception {
        when(claudeClient.interpretar(any(), any())).thenReturn(new ComandoInterpretado("registrar_venta",
            objectMapper.readTree("{\"items\":[{\"producto\":\"ASIS-1\",\"cantidad\":%d}]}".formatted(cantidad)), null));
        return llamar(post("/api/v1/asistente/mensaje"), "{\"mensaje\":\"registra la venta\"}")
            .get("respuesta").asString();
    }

    @Test
    @DisplayName("Exige caja abierta, descuenta stock con Kárdex, suma a la caja y rechaza cantidades negativas")
    void ventaPorAsistente() throws Exception {
        token = "Bearer " + llamar(post("/api/v1/auth/login"),
            "{\"username\":\"admin\",\"password\":\"admin123\"}").get("accessToken").asString();
        long id = llamar(post("/api/v1/productos"), """
            {"codigo":"ASIS-1","nombre":"Candado asistente","tipoProducto":"CANDADO","cantidadStock":10,
             "precioCompra":1,"precioVenta":15}
            """).get("id").asLong();

        assertThat(venderPorAsistente(2)).contains("no tienes una caja abierta");
        comprobar(id, 10, 1);

        llamar(post("/api/v1/caja/abrir"), "{\"montoApertura\": 0}");
        assertThat(venderPorAsistente(2)).contains("Venta registrada").contains("S/ 30.00");
        comprobar(id, 8, 2);

        assertThat(venderPorAsistente(-3)).doesNotContain("Venta registrada");
        assertThat(venderPorAsistente(50)).contains("No hay stock suficiente");
        comprobar(id, 8, 2);
        assertThat(llamar(get("/api/v1/caja/abierta"), null).get("montoIngresos").decimalValue())
            .isEqualByComparingTo("30");
    }

    private void comprobar(long id, int stock, int movimientosKardex) throws Exception {
        assertThat(llamar(get("/api/v1/productos/" + id), null).get("cantidadStock").asInt()).isEqualTo(stock);
        assertThat(llamar(get("/api/v1/productos/" + id + "/kardex"), null)).hasSize(movimientosKardex);
    }
}
