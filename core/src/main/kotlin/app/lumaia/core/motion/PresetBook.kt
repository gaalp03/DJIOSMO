package app.lumaia.core.motion

import app.lumaia.core.api.KeyValueStore
import app.lumaia.core.model.PoseDto
import app.lumaia.core.model.PresetDto
import app.lumaia.core.model.SequenceDto
import app.lumaia.core.protocol.Wire
import kotlinx.serialization.builtins.ListSerializer

/** Eight camera position presets and user sequences, persisted as JSON. */
class PresetBook(private val store: KeyValueStore) {
    companion object {
        const val SLOTS = 8
        private const val KEY_PRESETS = "gimbal.presets.v1"
        private const val KEY_SEQUENCES = "gimbal.sequences.v1"
    }

    private val presets = HashMap<Int, PresetDto>()
    private val sequences = LinkedHashMap<String, SequenceDto>()

    init {
        store.getString(KEY_PRESETS)?.let { s ->
            runCatching { Wire.json.decodeFromString(ListSerializer(PresetDto.serializer()), s) }
                .getOrNull()?.forEach { if (it.slot in 1..SLOTS) presets[it.slot] = it }
        }
        store.getString(KEY_SEQUENCES)?.let { s ->
            runCatching { Wire.json.decodeFromString(ListSerializer(SequenceDto.serializer()), s) }
                .getOrNull()?.forEach { sequences[it.id] = it }
        }
    }

    @Synchronized fun all(): List<PresetDto> = presets.values.sortedBy { it.slot }
    @Synchronized fun get(slot: Int): PresetDto? = presets[slot]

    @Synchronized fun save(slot: Int, pose: PoseDto, name: String? = null, transitionMs: Int? = null): PresetDto {
        require(slot in 1..SLOTS) { "slot" }
        val old = presets[slot]
        val p = PresetDto(slot, name?.take(24) ?: old?.name ?: "P$slot", pose, transitionMs ?: old?.transitionMs ?: 3000)
        presets[slot] = p
        persist()
        return p
    }

    @Synchronized fun update(slot: Int, name: String?, transitionMs: Int?): PresetDto? {
        val old = presets[slot] ?: return null
        val p = old.copy(name = name?.take(24) ?: old.name, transitionMs = (transitionMs ?: old.transitionMs).coerceIn(200, 120_000))
        presets[slot] = p
        persist()
        return p
    }

    @Synchronized fun delete(slot: Int) { presets.remove(slot); persist() }

    @Synchronized fun sequences(): List<SequenceDto> = sequences.values.toList()
    @Synchronized fun sequence(id: String): SequenceDto? = sequences[id]

    @Synchronized fun saveSequence(seq: SequenceDto) {
        require(seq.id.isNotBlank() && seq.steps.isNotEmpty() && seq.steps.size <= 32)
        require(seq.steps.all { it.slot in 1..SLOTS })
        sequences[seq.id] = seq.copy(name = seq.name.take(32))
        persist()
    }

    @Synchronized fun deleteSequence(id: String) { sequences.remove(id); persist() }

    private fun persist() {
        store.putString(KEY_PRESETS, Wire.json.encodeToString(ListSerializer(PresetDto.serializer()), all()))
        store.putString(KEY_SEQUENCES, Wire.json.encodeToString(ListSerializer(SequenceDto.serializer()), sequences.values.toList()))
    }
}
