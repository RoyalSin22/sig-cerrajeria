package com.cerrajeria.sig.asistente;

import com.cerrajeria.sig.asistente.dto.TurnoChat;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Claude no sabe que dia es: sin la fecha en el pedido, "agenda para mañana"
 * terminaba en un dia inventado.
 */
@DisplayName("ClaudeClient - pedido que se envia a Claude")
class ClaudeClientTest {

    private final ClaudeClient cliente = new ClaudeClient("clave", "modelo", new ObjectMapper());

    @Test
    @DisplayName("Incluye la fecha de hoy con el dia de la semana, para calcular 'mañana' o 'el viernes'")
    void incluyeLaFechaDeHoy() {
        var cuerpo = cliente.construirPedido(
            List.of(), "Agenda un cambio de chapa mañana a las 9am", LocalDate.of(2026, 12, 31));

        assertThat(cuerpo.path("system").asString()).contains("Hoy es jueves 2026-12-31");
    }

    @Test
    @DisplayName("Envia el mensaje nuevo al final, despues del historial")
    void mensajeNuevoAlFinal() {
        var historial = List.of(new TurnoChat("user", "hola"), new TurnoChat("assistant", "¿En qué te ayudo?"));

        var mensajes = cliente.construirPedido(historial, "stock de KW1", LocalDate.of(2026, 12, 22)).path("messages");

        assertThat(mensajes.size()).isEqualTo(3);
        assertThat(mensajes.get(2).path("role").asString()).isEqualTo("user");
        assertThat(mensajes.get(2).path("content").asString()).isEqualTo("stock de KW1");
    }
}
