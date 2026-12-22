package com.cerrajeria.sig.ventas;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface VentaRepository extends JpaRepository<Venta, Long> {

    /**
     * Lee la venta bloqueando su fila (SELECT ... FOR UPDATE) hasta el fin de la
     * transaccion: anularla dos veces a la vez no devuelve dos veces el stock ni el dinero.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT x FROM Venta x WHERE x.id = :id")
    Optional<Venta> findByIdParaActualizar(@Param("id") Long id);

    List<Venta> findByClienteIdOrderByFechaHoraDesc(Long clienteId);

    Page<Venta> findAllByOrderByFechaHoraDesc(Pageable pageable);

    @Query("SELECT v FROM Venta v WHERE v.fechaHora BETWEEN :desde AND :hasta ORDER BY v.fechaHora DESC")
    List<Venta> findEntreFechas(@Param("desde") LocalDateTime desde, @Param("hasta") LocalDateTime hasta);

    // Los agregados de reportes excluyen ventas anuladas a proposito: no deben
    // contarse como ingresos reales del negocio.
    @Query("SELECT COALESCE(SUM(v.montoTotal), 0) FROM Venta v WHERE v.anulada = false AND v.fechaHora BETWEEN :desde AND :hasta")
    BigDecimal totalEntreFechas(@Param("desde") LocalDateTime desde, @Param("hasta") LocalDateTime hasta);

    @Query("SELECT COUNT(v) FROM Venta v WHERE v.anulada = false AND v.fechaHora BETWEEN :desde AND :hasta")
    Long contarEntreFechas(@Param("desde") LocalDateTime desde, @Param("hasta") LocalDateTime hasta);

    @Query("""
        SELECT v.metodoPago AS metodoPago, COALESCE(SUM(v.montoTotal), 0) AS total
        FROM Venta v WHERE v.anulada = false AND v.fechaHora BETWEEN :desde AND :hasta
        GROUP BY v.metodoPago
        """)
    List<VentaPorMetodoPagoProjection> totalPorMetodoPago(@Param("desde") LocalDateTime desde, @Param("hasta") LocalDateTime hasta);

    /** RF-44: compras de cada cliente identificado en el rango (sin anuladas). */
    @Query("""
        SELECT c.id AS clave, c.nombre AS nombre, COUNT(v) AS cantidad, COALESCE(SUM(v.montoTotal), 0) AS total
        FROM Venta v JOIN v.cliente c
        WHERE v.anulada = false AND v.fechaHora BETWEEN :desde AND :hasta
        GROUP BY c.id, c.nombre
        """)
    List<com.cerrajeria.sig.reportes.TotalAgrupadoProjection> comprasPorCliente(@Param("desde") LocalDateTime desde, @Param("hasta") LocalDateTime hasta);

    /** Ventas de mostrador sin cliente asociado (la mayoria): no entran al ranking. */
    @Query("SELECT COALESCE(SUM(v.montoTotal), 0) FROM Venta v WHERE v.anulada = false AND v.cliente IS NULL AND v.fechaHora BETWEEN :desde AND :hasta")
    BigDecimal totalSinClienteEntreFechas(@Param("desde") LocalDateTime desde, @Param("hasta") LocalDateTime hasta);

    interface VentaPorMetodoPagoProjection {
        com.cerrajeria.sig.common.MetodoPago getMetodoPago();
        BigDecimal getTotal();
    }
}
