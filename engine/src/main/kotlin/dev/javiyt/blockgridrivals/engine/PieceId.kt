package dev.javiyt.blockgridrivals.engine

/**
 * Identificador estable de una forma del catálogo v1 (docs/REGLAS.md,
 * «Catálogo v1 y reparto»). El valor entero 0–11 es el contrato; no depende
 * del ordinal de ningún enum, de modo que reordenar la implementación no
 * altera los IDs expuestos.
 *
 * Los únicos IDs válidos son los del catálogo; [of] valida el rango para
 * datos externos (por ejemplo los índices de tandas de content/campaign.json).
 */
@JvmInline
value class PieceId(val id: Int) {

    companion object {
        const val MIN_ID: Int = 0
        const val MAX_ID: Int = 11

        /** Crea el [PieceId] con identificador [id], rechazando cualquier otro. */
        fun of(id: Int): PieceId {
            require(id in MIN_ID..MAX_ID) { "piece id $id outside catalog range $MIN_ID..$MAX_ID" }
            return PieceId(id)
        }
    }
}