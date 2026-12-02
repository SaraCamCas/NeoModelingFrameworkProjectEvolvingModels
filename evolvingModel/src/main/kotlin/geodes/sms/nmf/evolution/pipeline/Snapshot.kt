package geodes.sms.nmf.evolution.pipeline

import java.io.File

// id, nom et id des super-classes de la classe
data class ClassSnap(val id: Long, val name: String, val superTypes: Set<Long>)
// owner = id de la class, type = eType
data class AttributeSnap(val id: Long, val name: String, val owner: Long, val type: String?, val lowerBound: Int)
// target = identifiant de la classe cible
data class ReferenceSnap(val id: Long, val name: String, val owner: Long, val target: Long?, val containment: Boolean, val lowerBound: Int, val upperBound: Int)

// snapshot du MM, elem indexés par id Neo4j
data class MetamodelSnapshot(val classes: Map<Long, ClassSnap>, val attributes: Map<Long, AttributeSnap>, val references: Map<Long, ReferenceSnap>){
    private val directSubClasses: Map<Long, List<Long>> by lazy {
        val result = linkedMapOf<Long, MutableList<Long>>()
        for (c in classes.values)
            for (sup in c.superTypes)
                result.getOrPut(sup) { mutableListOf() }.add(c.id)
        result
    }

    // classId = suivie de toutes ses sous-classes
    fun withSubClasses(classId: Long): List<Long> {
        val result = linkedSetOf(classId)
        val toVisit = ArrayDeque(listOf(classId))
            while (toVisit.isNotEmpty()) {
                for (sub in directSubClasses[toVisit.removeFirst()].orEmpty()) {
                    if (result.add(sub))
                        toVisit.addLast(sub)
                }
            }
        return result.toList()
    }

    // écrit le snapshot :
    // C|id|nom|supers
    // A|id|nom|classe|type|borne
    // R|id|nom|classe|cible|containment|borne|borne
    fun save(file: File) {
        fun clean(s: String?) = (s ?: "").replace("|", "/").replace("\n", " ")
        file.parentFile?.mkdirs()
        file.writeText(buildString {
            for (c in classes.values)
                appendLine("C|${c.id}|${clean(c.name)}|${c.superTypes.joinToString(",")}")
            for (a in attributes.values)
                appendLine("A|${a.id}|${clean(a.name)}|${a.owner}|${clean(a.type)}|${a.lowerBound}")
            for (r in references.values)
                appendLine("R|${r.id}|${clean(r.name)}|${r.owner}|${r.target ?: ""}|${r.containment}|${r.lowerBound}|${r.upperBound}")
        })
    }

    companion object {
        fun load(file: File): MetamodelSnapshot {
            val classes = linkedMapOf<Long, ClassSnap>()
            val attributes = linkedMapOf<Long, AttributeSnap>()
            val references = linkedMapOf<Long, ReferenceSnap>()
            for (line in file.readLines().filter { it.isNotBlank() }) {
                val f = line.split("|")
                when (f[0]) {
                    "C" -> classes[f[1].toLong()] = ClassSnap(
                        f[1].toLong(), f[2],
                        f[3].split(",").filter { it.isNotEmpty() }.map { it.toLong() }.toSet()
                    )

                    "A" -> attributes[f[1].toLong()] = AttributeSnap(
                        f[1].toLong(), f[2], f[3].toLong(),
                        f[4].ifEmpty { null }, f[5].toInt()
                    )

                    "R" -> references[f[1].toLong()] = ReferenceSnap(
                        f[1].toLong(), f[2], f[3].toLong(),
                        f[4].toLongOrNull(), f[5].toBoolean(), f[6].toInt(), f[7].toInt()
                    )

                    else -> error("Ligne invalide : $line")
                }
            }
            return MetamodelSnapshot(classes, attributes, references)
        }
    }
}
