package com.cerrajeria.sig.asistente;

import com.cerrajeria.sig.asistente.dto.ComandoInterpretado;
import com.cerrajeria.sig.clientes.Cliente;
import com.cerrajeria.sig.clientes.ClienteRepository;
import com.cerrajeria.sig.common.exception.CajaNoAbiertaException;
import com.cerrajeria.sig.common.exception.StockInsuficienteException;
import com.cerrajeria.sig.domicilio.ServicioDomicilioService;
import com.cerrajeria.sig.domicilio.dto.ServicioDomicilioRequest;
import com.cerrajeria.sig.domicilio.dto.ServicioDomicilioResponse;
import com.cerrajeria.sig.inventario.Producto;
import com.cerrajeria.sig.inventario.ProductoRepository;
import com.cerrajeria.sig.ordenes.EstadoOrden;
import com.cerrajeria.sig.ordenes.OrdenTrabajoRepository;
import com.cerrajeria.sig.usuarios.Role;
import com.cerrajeria.sig.usuarios.Usuario;
import com.cerrajeria.sig.ventas.VentaService;
import com.cerrajeria.sig.ventas.dto.ItemVentaRequest;
import com.cerrajeria.sig.ventas.dto.VentaCreateRequest;
import com.cerrajeria.sig.ventas.dto.VentaResponse;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Lo que el asistente hace con cada accion que interpreta Claude. Claude se
 * simula: aqui importa que nunca registre algo distinto de lo que se pidio.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AsistenteIAService - acciones del asistente")
class AsistenteIAServiceTest {

    @Mock private ProductoRepository productoRepository;
    @Mock private ClienteRepository clienteRepository;
    @Mock private OrdenTrabajoRepository ordenTrabajoRepository;
    @Mock private VentaService ventaService;
    @Mock private ServicioDomicilioService servicioDomicilioService;
    @Mock private ClaudeClient claudeClient;
    @Spy private Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @InjectMocks
    private AsistenteIAService service;

    private final Usuario usuario = new Usuario();

    @BeforeEach
    void preparar() {
        usuario.setUsername("empleado1");
        usuario.setRole(Role.ROLE_EMPLOYEE);
    }

    /** Respuesta del asistente cuando Claude elige esa herramienta con esos parametros. */
    private String ejecutar(String herramienta, String parametrosJson) {
        when(claudeClient.interpretar(any(), any())).thenReturn(
            new ComandoInterpretado(herramienta, new ObjectMapper().readTree(parametrosJson), null));
        return service.responder(usuario, List.of(), "mensaje");
    }

    private static Producto producto(long id, String nombre, int stock, String precioDuplicado) {
        Producto p = new Producto();
        p.setId(id);
        p.setCodigo("COD-" + id);
        p.setNombre(nombre);
        p.setCantidadStock(stock);
        p.setPrecioDuplicado(precioDuplicado == null ? null : new BigDecimal(precioDuplicado));
        return p;
    }

    private static Cliente cliente(long id, String nombre) {
        Cliente c = new Cliente();
        c.setId(id);
        c.setNombre(nombre);
        c.setTelefono("987654321");
        return c;
    }

    private VentaCreateRequest ventaRegistrada() {
        var captor = ArgumentCaptor.forClass(VentaCreateRequest.class);
        verify(ventaService).crear(captor.capture());
        return captor.getValue();
    }

    private void ventaResponde(String total) {
        when(ventaService.crear(any())).thenReturn(new VentaResponse(
            1L, null, "empleado1", null, new BigDecimal(total), "EFECTIVO", List.of(), false, List.of()));
    }

    // --- Conversacion ---

    @Test
    @DisplayName("Sin acción, responde el texto de Claude y no toca nada")
    void textoLibre() {
        when(claudeClient.interpretar(any(), any())).thenReturn(new ComandoInterpretado(null, null, "¿Cuántas?"));

        assertThat(service.responder(usuario, List.of(), "vendí llaves")).isEqualTo("¿Cuántas?");
        verifyNoInteractions(ventaService, servicioDomicilioService);
    }

    @Test
    @DisplayName("Actúa como el usuario que escribe y no deja su sesión puesta, ni si Claude falla")
    void actuaComoElUsuario() {
        when(claudeClient.interpretar(any(), any())).thenAnswer(inv -> {
            assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo("empleado1");
            throw new IllegalStateException("sin conexión");
        });

        assertThatThrownBy(() -> service.responder(usuario, List.of(), "hola"))
            .isInstanceOf(IllegalStateException.class).hasMessage("sin conexión");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    // --- Consultas ---

    @Test
    @DisplayName("Stock: informa la cantidad y avisa si está bajo")
    void consultarStock() {
        when(productoRepository.buscar("KW1")).thenReturn(List.of(producto(1, "Llave KW1", 3, null)));

        assertThat(ejecutar("consultar_stock", "{\"producto\":\"KW1\"}"))
            .contains("Llave KW1").contains("3 unidades").contains("stock bajo");
    }

    @ParameterizedTest
    @ValueSource(strings = {"KW1", "kw1", " KW1 ", "Llave KW1", "COD-1"})
    @DisplayName("KW1 no se confunde con KW10: gana el código, el nombre o la palabra exacta")
    void coincidenciaExacta(String pedido) {
        when(productoRepository.buscar(pedido.trim())).thenReturn(
            List.of(producto(1, "Llave KW1", 30, null), producto(10, "Llave KW10", 40, null)));

        assertThat(ejecutar("consultar_stock", "{\"producto\":\"" + pedido + "\"}"))
            .contains("Llave KW1 (COD-1)").contains("30 unidades");
    }

    @Test
    @DisplayName("KW1 con varias llaves KW1 (roja, KW1-A): sigue preguntando cuál")
    void variasConLaMismaPalabra() {
        when(productoRepository.buscar("KW1")).thenReturn(List.of(producto(1, "Llave KW1 roja", 30, null),
            producto(2, "Llave KW1-A", 40, null), producto(10, "Llave KW10", 40, null)));

        assertThat(ejecutar("consultar_stock", "{\"producto\":\"KW1\"}")).contains("varios productos");
    }

    @Test
    @DisplayName("Si la búsqueda llegó a su tope de 20, no elige por palabra: podría haber otra que no se ve")
    void busquedaCortada() {
        var encontrados = new ArrayList<>(List.of(producto(1, "Llave KW1 azul", 30, null)));
        for (int i = 10; i < 29; i++) encontrados.add(producto(i, "Llave KW" + (100 + i), 5, null));
        when(productoRepository.buscar("KW1")).thenReturn(encontrados);

        assertThat(ejecutar("consultar_stock", "{\"producto\":\"KW1\"}")).contains("varios productos");
    }

    @Test
    @DisplayName("Trabajos pendientes: total y cuántos están listos")
    void trabajosPendientes() {
        when(ordenTrabajoRepository.countByEstadoNotIn(EstadoOrden.FINALES)).thenReturn(5L);
        when(ordenTrabajoRepository.countByEstado(EstadoOrden.LISTO)).thenReturn(2L);

        assertThat(ejecutar("consultar_trabajos_pendientes", "{}")).contains("pendientes: 5").contains("2 ya están");
    }

    // --- Ventas ---

    @Test
    @DisplayName("Venta: registra cada producto con su cantidad y método de pago")
    void registrarVenta() {
        when(productoRepository.buscar("candado")).thenReturn(List.of(producto(1, "Candado", 10, null)));
        when(productoRepository.buscar("llavero")).thenReturn(List.of(producto(2, "Llavero", 10, null)));
        ventaResponde("25.00");

        String respuesta = ejecutar("registrar_venta", """
            {"items":[{"producto":"candado","cantidad":2},{"producto":"llavero","cantidad":1}],"metodo_pago":"YAPE"}
            """);

        assertThat(respuesta).contains("Venta registrada").contains("2 × Candado").contains("S/ 25.00");
        VentaCreateRequest venta = ventaRegistrada();
        assertThat(venta.metodoPago()).isEqualTo("YAPE");
        assertThat(venta.items()).containsExactly(
            new ItemVentaRequest(1L, 2, false), new ItemVentaRequest(2L, 1, false));
    }

    @Test
    @DisplayName("Venta de llave: por defecto es duplicado y en efectivo")
    void llavePorDefectoEsDuplicado() {
        when(productoRepository.buscar("KW1")).thenReturn(List.of(producto(1, "Llave KW1", 10, "5.00")));
        ventaResponde("10.00");

        assertThat(ejecutar("registrar_venta", "{\"items\":[{\"producto\":\"KW1\",\"cantidad\":2}]}"))
            .contains("duplicado de Llave KW1");
        VentaCreateRequest venta = ventaRegistrada();
        assertThat(venta.metodoPago()).isEqualTo("EFECTIVO");
        assertThat(venta.items()).containsExactly(new ItemVentaRequest(1L, 2, true));
    }

    @Test
    @DisplayName("Venta de llave virgen: si la piden sola, no se cobra como duplicado")
    void llaveSola() {
        when(productoRepository.buscar("KW1")).thenReturn(List.of(producto(1, "Llave KW1", 10, "5.00")));
        ventaResponde("4.00");

        ejecutar("registrar_venta", "{\"items\":[{\"producto\":\"KW1\",\"cantidad\":2,\"duplicado\":false}]}");

        assertThat(ventaRegistrada().items()).containsExactly(new ItemVentaRequest(1L, 2, false));
    }

    @Test
    @DisplayName("Venta con un producto que no existe: no registra ni los que sí encontró")
    void productoInexistente() {
        when(productoRepository.buscar("candado")).thenReturn(List.of(producto(1, "Candado", 10, null)));
        when(productoRepository.buscar("xyz")).thenReturn(List.of());

        assertThat(ejecutar("registrar_venta", """
            {"items":[{"producto":"candado","cantidad":1},{"producto":"xyz","cantidad":1}]}
            """)).contains("No encontré").contains("xyz").contains("No registré nada");
        verifyNoInteractions(ventaService);
    }

    @Test
    @DisplayName("Venta con un nombre ambiguo: pregunta cuál y no registra")
    void productoAmbiguo() {
        when(productoRepository.buscar("yale")).thenReturn(
            List.of(producto(1, "Chapa Yale", 5, null), producto(2, "Candado Yale", 5, null)));

        assertThat(ejecutar("registrar_venta", "{\"items\":[{\"producto\":\"yale\",\"cantidad\":1}]}"))
            .contains("Chapa Yale").contains("Candado Yale").contains("No registré nada");
        verifyNoInteractions(ventaService);
    }

    @Test
    @DisplayName("Venta de KW1 habiendo KW10: registra KW1")
    void ventaConCoincidenciaExacta() {
        when(productoRepository.buscar("KW1")).thenReturn(
            List.of(producto(10, "Llave KW10", 40, null), producto(1, "Llave KW1", 30, null)));
        ventaResponde("4.00");

        assertThat(ejecutar("registrar_venta", "{\"items\":[{\"producto\":\"KW1\",\"cantidad\":1}]}"))
            .contains("1 × Llave KW1\n");
        assertThat(ventaRegistrada().items()).containsExactly(new ItemVentaRequest(1L, 1, false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-3"})
    @DisplayName("Venta con cantidad cero o negativa: no registra (sumaría stock y restaría de la caja)")
    void cantidadInvalida(String cantidad) {
        when(productoRepository.buscar("candado")).thenReturn(List.of(producto(1, "Candado", 10, null)));

        assertThat(ejecutar("registrar_venta",
            "{\"items\":[{\"producto\":\"candado\",\"cantidad\":" + cantidad + "}]}"))
            .contains("La cantidad debe ser mayor a cero");
        verifyNoInteractions(ventaService);
    }

    @Test
    @DisplayName("Venta sin productos: no registra una venta vacía")
    void ventaVacia() {
        assertThat(ejecutar("registrar_venta", "{\"items\":[]}")).contains("al menos un producto");
        verifyNoInteractions(ventaService);
    }

    @Test
    @DisplayName("Venta sin caja abierta: explica qué hacer (regla de negocio 1)")
    void sinCaja() {
        when(productoRepository.buscar("candado")).thenReturn(List.of(producto(1, "Candado", 10, null)));
        when(ventaService.crear(any())).thenThrow(new CajaNoAbiertaException("sin caja"));

        assertThat(ejecutar("registrar_venta", "{\"items\":[{\"producto\":\"candado\",\"cantidad\":1}]}"))
            .contains("no tienes una caja abierta");
    }

    @Test
    @DisplayName("Venta sin stock suficiente: lo dice")
    void sinStock() {
        when(productoRepository.buscar("candado")).thenReturn(List.of(producto(1, "Candado", 1, null)));
        when(ventaService.crear(any())).thenThrow(new StockInsuficienteException("Candado"));

        assertThat(ejecutar("registrar_venta", "{\"items\":[{\"producto\":\"candado\",\"cantidad\":9}]}"))
            .contains("No hay stock suficiente");
    }

    // --- Domicilio ---

    private static final String SERVICIO = """
        {"cliente":"%s","direccion":"%s","fecha":"2026-12-23","hora":"09:00","tipo_servicio":"Cambio de chapa"}
        """;

    @Test
    @DisplayName("Domicilio: agenda con los datos pedidos y el teléfono del cliente")
    void agendar() {
        when(clienteRepository.buscar("Rosa")).thenReturn(List.of(cliente(4, "Rosa Díaz")));
        when(servicioDomicilioService.crear(any())).thenReturn(new ServicioDomicilioResponse(
            1L, "Rosa Díaz", "Av. Lima 123", "987654321", LocalDate.of(2026, 12, 23), LocalTime.of(9, 0),
            "Cambio de chapa", null, "PROGRAMADO", null, null, null));

        assertThat(ejecutar("agendar_servicio_domicilio", SERVICIO.formatted("Rosa", "Av. Lima 123")))
            .contains("Servicio agendado").contains("2026-12-23 a las 09:00");

        var captor = ArgumentCaptor.forClass(ServicioDomicilioRequest.class);
        verify(servicioDomicilioService).crear(captor.capture());
        assertThat(captor.getValue()).isEqualTo(new ServicioDomicilioRequest(4L, "Av. Lima 123", "987654321",
            LocalDate.of(2026, 12, 23), LocalTime.of(9, 0), "Cambio de chapa", "Agendado por el asistente de IA"));
    }

    @Test
    @DisplayName("Domicilio con cliente inexistente o ambiguo: no agenda")
    void agendarClienteDudoso() {
        when(clienteRepository.buscar("Rosa")).thenReturn(List.of());
        assertThat(ejecutar("agendar_servicio_domicilio", SERVICIO.formatted("Rosa", "Av. Lima 123")))
            .contains("Regístralo primero");

        when(clienteRepository.buscar("Rosa")).thenReturn(List.of(cliente(4, "Rosa Díaz"), cliente(5, "Rosa Paz")));
        assertThat(ejecutar("agendar_servicio_domicilio", SERVICIO.formatted("Rosa", "Av. Lima 123")))
            .contains("Rosa Díaz, Rosa Paz");

        verifyNoInteractions(servicioDomicilioService);
    }

    @Test
    @DisplayName("Domicilio sin dirección: la pide en vez de agendar a ciegas")
    void agendarSinDireccion() {
        when(clienteRepository.buscar("Rosa")).thenReturn(List.of(cliente(4, "Rosa Díaz")));

        assertThat(ejecutar("agendar_servicio_domicilio", SERVICIO.formatted("Rosa", "")))
            .contains("La dirección es obligatoria");
        verifyNoInteractions(servicioDomicilioService);
    }
}
