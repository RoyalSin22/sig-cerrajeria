package com.cerrajeria.sig.common.exception;

/** Demasiados intentos fallidos de ingreso seguidos: hay que esperar antes de volver a probar. */
public class DemasiadosIntentosException extends RuntimeException {
    public DemasiadosIntentosException(String message) {
        super(message);
    }
}
