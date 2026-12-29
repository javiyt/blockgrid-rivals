package dev.javiyt.blockgridrivals.engine

/**
 * Stable identifier of a shape in catalog v1 (docs/RULES.md,
 * «Catalog v1 and dealing»). The integer value 0–11 is the contract; it does
 * not depend on the ordinal of any enum, so reordering the implementation
 * does not change the exposed IDs.
 *
 * The only valid IDs are those of the catalog; [of] validates the range for
 * external data (for example the batch indices of content/campaign.json).
 */
@JvmInline
value class PieceId(val id: Int) {

    companion object {
        const val MIN_ID: Int = 0
        const val MAX_ID: Int = 11

        /** Creates the [PieceId] with identifier [id], rejecting any other. */
        fun of(id: Int): PieceId {
            require(id in MIN_ID..MAX_ID) { "piece id $id outside catalog range $MIN_ID..$MAX_ID" }
            return PieceId(id)
        }
    }
}
