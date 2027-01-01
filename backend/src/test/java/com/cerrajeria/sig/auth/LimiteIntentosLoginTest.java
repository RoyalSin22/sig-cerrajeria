package com.cerrajeria.sig.auth;

import com.cerrajeria.sig.common.exception.DemasiadosIntentosException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("LimiteIntentosLogin - espera tras varios intentos fallidos")
class LimiteIntentosLoginTest {

    private static final Instant INICIO = Instant.parse("2027-01-04T15:00:00Z");

    private final LimiteIntentosLogin limite = new LimiteIntentosLogin();

    private void fallar(int veces) {
        for (int i = 0; i < veces; i++) limite.registrarIntento("admin", INICIO);
    }

    @Test
    @DisplayName("Al sexto intento avisa cuánto falta y al minuto deja probar de nuevo")
    void frenaYLuegoPermite() {
        fallar(5);

        assertThatThrownBy(() -> limite.registrarIntento("admin", INICIO.plusSeconds(20)))
            .isInstanceOf(DemasiadosIntentosException.class)
            .hasMessageContaining("40 segundos");
        // Insistir durante la espera no la alarga
        assertThatCode(() -> limite.registrarIntento("admin", INICIO.plusSeconds(60))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Un ingreso correcto pone la cuenta en cero")
    void ingresoCorrecto_reinicia() {
        fallar(4);
        limite.ingresoCorrecto("admin");

        assertThatCode(() -> fallar(5)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("La espera de un usuario no afecta a otro")
    void cuentaPorUsuario() {
        fallar(5);

        assertThatCode(() -> limite.registrarIntento("empleado", INICIO)).doesNotThrowAnyException();
    }
}
