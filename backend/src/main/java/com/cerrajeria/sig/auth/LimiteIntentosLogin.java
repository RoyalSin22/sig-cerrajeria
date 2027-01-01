package com.cerrajeria.sig.auth;

import com.cerrajeria.sig.common.exception.DemasiadosIntentosException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Freno a quien prueba contrasenas: tras 5 intentos fallidos seguidos de un
 * usuario, hay que esperar 1 minuto. Nunca bloquea la cuenta de forma
 * permanente, para no dejar a nadie fuera en plena atencion.
 *
 * Cuenta por usuario y no por IP: detras de nginx y Tailscale, la PC y los
 * celulares pueden llegar con la misma direccion. Cuenta tambien los usuarios
 * que no existen, para no revelar cuales si. Vive en memoria (hay un solo
 * backend): reiniciarlo pone los contadores en cero.
 */
@Slf4j
@Component
public class LimiteIntentosLogin {

    static final int MAX_FALLOS = 5;
    static final Duration ESPERA = Duration.ofMinutes(1);
    private static final int TAMANO_PARA_LIMPIAR = 1000;

    private record Intentos(int cantidad, Instant ultimo) {
        boolean vencido(Instant ahora) {
            return !ahora.isBefore(ultimo.plus(ESPERA));
        }
    }

    private final Map<String, Intentos> porUsuario = new ConcurrentHashMap<>();

    /**
     * Se llama ANTES de verificar la contrasena: el intento se cuenta de
     * entrada, asi muchos pedidos a la vez no pasan todos antes del primer fallo.
     */
    public void registrarIntento(String username) {
        registrarIntento(username, Instant.now());
    }

    void registrarIntento(String username, Instant ahora) {
        if (porUsuario.size() > TAMANO_PARA_LIMPIAR) {
            porUsuario.values().removeIf(i -> i.vencido(ahora));
        }
        porUsuario.compute(username, (u, previos) -> {
            if (previos == null || previos.vencido(ahora)) {
                return new Intentos(1, ahora);
            }
            if (previos.cantidad() >= MAX_FALLOS) {
                // Sin el nombre: a veces se escribe la contrasena en el campo de usuario
                log.warn("Ingreso frenado: {} intentos fallidos seguidos de un mismo usuario", MAX_FALLOS);
                long segundos = Math.max(1, Duration.between(ahora, previos.ultimo().plus(ESPERA)).toSeconds());
                throw new DemasiadosIntentosException("Demasiados intentos fallidos. Espera "
                    + segundos + (segundos == 1 ? " segundo" : " segundos") + " y vuelve a probar.");
            }
            return new Intentos(previos.cantidad() + 1, ahora);
        });
    }

    /** La contrasena era correcta: la cuenta vuelve a cero. */
    public void ingresoCorrecto(String username) {
        porUsuario.remove(username);
    }
}
