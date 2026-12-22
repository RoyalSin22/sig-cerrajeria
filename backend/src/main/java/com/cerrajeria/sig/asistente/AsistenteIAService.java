package com.cerrajeria.sig.asistente;

import com.cerrajeria.sig.asistente.dto.ComandoInterpretado;
import com.cerrajeria.sig.asistente.dto.TurnoChat;
import com.cerrajeria.sig.clientes.Cliente;
import com.cerrajeria.sig.clientes.ClienteRepository;
import com.cerrajeria.sig.common.exception.CajaNoAbiertaException;
import com.cerrajeria.sig.common.exception.StockInsuficienteException;
import com.cerrajeria.sig.domicilio.ServicioDomicilioService;
import com.cerrajeria.sig.domicilio.dto.ServicioDomicilioRequest;
import com.cerrajeria.sig.inventario.Producto;
import com.cerrajeria.sig.inventario.ProductoRepository;
import com.cerrajeria.sig.ordenes.EstadoOrden;
import com.cerrajeria.sig.ordenes.OrdenTrabajoRepository;
import com.cerrajeria.sig.usuarios.Usuario;
import com.cerrajeria.sig.ventas.VentaService;
import com.cerrajeria.sig.ventas.dto.ItemVentaRequest;
import com.cerrajeria.sig.ventas.dto.VentaCreateRequest;
import tools.jackson.databind.JsonNode;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * El "cerebro" del asistente de IA (Fase 12): interpreta un mensaje en
 * lenguaje natural y ejecuta la accion resultante reutilizando los MISMOS
 * servicios que usa el resto del sistema (VentaService, ServicioDomicilioService,
 * etc.), de forma que las 3 reglas de negocio se cumplen igual sin importar
 * el canal (chat dentro de la app, o WhatsApp — ver whatsapp/ComandoWhatsAppService).
 */
@Service
@RequiredArgsConstructor
public class AsistenteIAService {

    /** Tope de ProductoRepository.buscar: con tantos resultados puede haber mas sin mostrar. */
    private static final int TOPE_BUSQUEDA = 20;

    private final ProductoRepository productoRepository;
    private final ClienteRepository clienteRepository;
    private final OrdenTrabajoRepository ordenTrabajoRepository;
    private final VentaService ventaService;
    private final ServicioDomicilioService servicioDomicilioService;
    private final ClaudeClient claudeClient;
    private final Validator validator;

    /**
     * Punto de entrada unico para cualquier canal: autentica temporalmente
     * como el usuario dado (para que los servicios internos resuelvan bien
     * "quien esta operando"), interpreta el mensaje con el historial dado,
     * ejecuta la accion, y devuelve la respuesta en texto.
     */
    public String responder(Usuario usuario, List<TurnoChat> historial, String mensaje) {
        autenticarComo(usuario);
        try {
            return ejecutar(historial, mensaje);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private String ejecutar(List<TurnoChat> historial, String texto) {
        ComandoInterpretado comando = claudeClient.interpretar(historial, texto);

        if (!comando.tieneAccion()) {
            return comando.textoLibre();
        }

        try {
            return switch (comando.herramienta()) {
                case "consultar_stock" -> consultarStock(comando.parametros());
                case "registrar_venta" -> registrarVenta(comando.parametros());
                case "agendar_servicio_domicilio" -> agendarServicio(comando.parametros());
                case "consultar_trabajos_pendientes" -> consultarTrabajosPendientes();
                default -> "No sé cómo hacer eso todavía.";
            };
        } catch (CajaNoAbiertaException ex) {
            return "No puedo hacer eso: no tienes una caja abierta. Ábrela primero desde la pantalla de Caja.";
        } catch (StockInsuficienteException ex) {
            return "No hay stock suficiente: " + ex.getMessage();
        } catch (IllegalArgumentException ex) {
            return ex.getMessage();
        } catch (Exception ex) {
            return "Algo salió mal al procesar tu pedido. Intenta de nuevo o hazlo desde la pantalla correspondiente.";
        }
    }

    private String consultarStock(JsonNode params) {
        String termino = params.path("producto").asString();
        List<Producto> encontrados = buscarProductos(termino);

        if (encontrados.isEmpty()) {
            return "No encontré ningún producto que coincida con \"" + termino + "\".";
        }
        if (encontrados.size() > 1) {
            return "Encontré varios productos con ese nombre:\n" + listarProductos(encontrados) +
                "\n¿Cuál te interesa? Sé más específico.";
        }

        Producto p = encontrados.get(0);
        return "%s (%s): %d unidades en stock%s"
            .formatted(p.getNombre(), p.getCodigo(), p.getCantidadStock(),
                p.tieneBajoStock() ? " ⚠️ está en stock bajo" : "");
    }

    private String registrarVenta(JsonNode params) {
        List<ItemVentaRequest> items = new ArrayList<>();
        List<String> resumen = new ArrayList<>();

        for (JsonNode item : params.path("items")) {
            String nombreProducto = item.path("producto").asString();
            int cantidad = item.path("cantidad").asInt();

            List<Producto> encontrados = buscarProductos(nombreProducto);
            if (encontrados.isEmpty()) {
                return "No encontré el producto \"" + nombreProducto + "\". No registré nada — corrígelo e intenta de nuevo.";
            }
            if (encontrados.size() > 1) {
                return "Hay varios productos que coinciden con \"" + nombreProducto + "\":\n" + listarProductos(encontrados) +
                    "\nSé más específico. No registré nada.";
            }

            Producto p = encontrados.get(0);
            // Una llave con precio de duplicado se cobra como duplicado salvo que pidan la llave sola
            boolean duplicado = p.getPrecioDuplicado() != null && item.path("duplicado").asBoolean(true);
            items.add(new ItemVentaRequest(p.getId(), cantidad, duplicado));
            resumen.add(cantidad + " × " + (duplicado ? "duplicado de " : "") + p.getNombre());
        }

        String metodoPagoTexto = params.path("metodo_pago").asString("EFECTIVO");
        var venta = ventaService.crear(validado(new VentaCreateRequest(null, metodoPagoTexto, items, null)));

        return "Venta registrada ✅\n" + String.join("\n", resumen) +
            "\nTotal: S/ " + venta.montoTotal();
    }

    private String agendarServicio(JsonNode params) {
        String nombreCliente = params.path("cliente").asString();
        List<Cliente> encontrados = clienteRepository.buscar(nombreCliente);

        if (encontrados.isEmpty()) {
            return "No encontré ningún cliente llamado \"" + nombreCliente + "\". Regístralo primero.";
        }
        if (encontrados.size() > 1) {
            return "Hay varios clientes que coinciden con \"" + nombreCliente + "\": " +
                encontrados.stream().map(Cliente::getNombre).reduce((a, b) -> a + ", " + b).orElse("") +
                ". Sé más específico.";
        }

        Cliente cliente = encontrados.get(0);
        var request = new ServicioDomicilioRequest(
            cliente.getId(),
            params.path("direccion").asString(),
            cliente.getTelefono(),
            LocalDate.parse(params.path("fecha").asString()),
            LocalTime.parse(params.path("hora").asString()),
            params.path("tipo_servicio").asString(),
            "Agendado por el asistente de IA"
        );

        var servicio = servicioDomicilioService.crear(validado(request));
        return "Servicio agendado ✅\n%s — %s\n%s a las %s"
            .formatted(cliente.getNombre(), servicio.tipoServicio(), servicio.fecha(), servicio.hora());
    }

    private String consultarTrabajosPendientes() {
        long pendientes = ordenTrabajoRepository.countByEstadoNotIn(EstadoOrden.FINALES);
        long listos = ordenTrabajoRepository.countByEstado(EstadoOrden.LISTO);
        return "Trabajos pendientes: %d\nDe esos, %d ya están listos para entregar.".formatted(pendientes, listos);
    }

    /**
     * Las reglas de los DTO (cantidad mayor a cero, direccion obligatoria) las
     * aplica @Valid en los controladores, y el asistente no pasa por ellos: sin
     * esto, una cantidad negativa sumaba stock y restaba de la caja.
     */
    private <T> T validado(T request) {
        var errores = validator.validate(request);
        if (!errores.isEmpty()) {
            throw new IllegalArgumentException("No registré nada: " + errores.stream()
                .map(ConstraintViolation::getMessage).distinct().sorted().collect(Collectors.joining(". ")) + ".");
        }
        return request;
    }

    /**
     * La busqueda es por texto contenido: "KW1" tambien trae "KW10", y como
     * habia varios nunca se podia elegir KW1. Si uno solo coincide exacto por
     * codigo, por nombre o por palabra completa, es ese; si no, se devuelven
     * todos y el asistente pregunta cual.
     */
    private List<Producto> buscarProductos(String texto) {
        String termino = texto.trim();
        List<Producto> encontrados = productoRepository.buscar(termino);

        List<Predicate<Producto>> criterios = new ArrayList<>();
        criterios.add(p -> p.getCodigo().equalsIgnoreCase(termino));
        criterios.add(p -> p.getNombre().equalsIgnoreCase(termino));
        if (encontrados.size() < TOPE_BUSQUEDA) {
            criterios.add(p -> tienePalabra(p.getNombre(), termino) || tienePalabra(p.getCodigo(), termino));
        }
        for (Predicate<Producto> criterio : criterios) {
            List<Producto> exactos = encontrados.stream().filter(criterio).toList();
            if (exactos.size() == 1) {
                return exactos;
            }
        }
        return encontrados;
    }

    /** "KW1" esta como palabra en "Llave KW1" y "Llave KW1-A", pero no en "Llave KW10". */
    private static boolean tienePalabra(String texto, String palabra) {
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(palabra) + "(?![\\p{L}\\p{N}])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(texto).find();
    }

    private String listarProductos(List<Producto> productos) {
        return productos.stream()
            .limit(5)
            .map(p -> "• " + p.getNombre() + " (" + p.getCodigo() + ")")
            .reduce((a, b) -> a + "\n" + b)
            .orElse("");
    }

    private void autenticarComo(Usuario usuario) {
        var authorities = List.of(new SimpleGrantedAuthority(usuario.getRole().name()));
        var auth = new UsernamePasswordAuthenticationToken(usuario.getUsername(), null, authorities);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}
