package geodes.sms.nmf.evolution.pipeline

import java.io.File

// id, nom, id des super-classes, et abstract (aucune instance directe)
data class ClassSnap(val id: Long, val name: String, val superTypes: Set<Long>, val abstract: Boolean = false)
// owner = id de la class, type = eType
data class AttributeSnap(val id: Long, val name: String, val owner: Long, val type: String?, val lowerBound: Int)
// target = identifiant de la classe cible, opposite = identifiant de la référence opposée (eOpposite)
data class ReferenceSnap(
    val id: Long, val name: String, val owner: Long, val target: Long?, val containment: Boolean,
    val lowerBound: Int, val upperBound: Int, val opposite: Long? = null
)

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

    // classId suivie de toutes ses super-classes
    fun withSuperClasses(classId: Long): List<Long> {
        val result = linkedSetOf(classId)
        val toVisit = ArrayDeque(listOf(classId))
        while (toVisit.isNotEmpty()) {
            for (sup in classes[toVisit.removeFirst()]?.superTypes.orEmpty()) {
                if (result.add(sup))
                    toVisit.addLast(sup)
            }
        }
        return result.toList()
    }

    /** Le métamodèle en lignes de texte, sans les identifiants Neo4j : pour l'afficher et comparer deux métamodèles. */
    fun describe(): List<String> {
        fun name(id: Long?) = classes[id]?.name ?: "?"
        return classes.values.sortedBy { it.name }.flatMap { c ->
            val supers = c.superTypes.map(::name).sorted()
            listOf((if (c.abstract) "abstract " else "") + "class ${c.name}" + if (supers.isEmpty()) "" else " extends ${supers.joinToString()}") +
                attributes.values.filter { it.owner == c.id }.sortedBy { it.name }
                    .map { "    attr ${c.name}.${it.name} : ${it.type}" + if (it.lowerBound > 0) " [mandatory]" else "" } +
                references.values.filter { it.owner == c.id }.sortedBy { it.name }.map {
                    val upper = if (it.upperBound < 0) "*" else it.upperBound.toString()
                    "    ref  ${c.name}.${it.name} -> ${name(it.target)} [${it.lowerBound}..$upper]" +
                        (if (it.containment) " containment" else "") +
                        (references[it.opposite]?.let { o -> " opposite ${o.name}" } ?: "")
                }
        }
    }

    // écrit le snapshot :
    // C|id|nom|supers|abstract
    // A|id|nom|classe|type|borne
    // R|id|nom|classe|cible|containment|borne|borne|opposée
    fun save(file: File) {
        fun clean(s: String?) = (s ?: "").replace("|", "/").replace("\n", " ")
        file.parentFile?.mkdirs()
        file.writeText(buildString {
            for (c in classes.values)
                appendLine("C|${c.id}|${clean(c.name)}|${c.superTypes.joinToString(",")}|${c.abstract}")
            for (a in attributes.values)
                appendLine("A|${a.id}|${clean(a.name)}|${a.owner}|${clean(a.type)}|${a.lowerBound}")
            for (r in references.values)
                appendLine("R|${r.id}|${clean(r.name)}|${r.owner}|${r.target ?: ""}|${r.containment}|${r.lowerBound}|${r.upperBound}|${r.opposite ?: ""}")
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
                        f[3].split(",").filter { it.isNotEmpty() }.map { it.toLong() }.toSet(),
                        f.getOrNull(4).toBoolean() // absent dans les anciens fichiers
                    )

                    "A" -> attributes[f[1].toLong()] = AttributeSnap(
                        f[1].toLong(), f[2], f[3].toLong(),
                        f[4].ifEmpty { null }, f[5].toInt()
                    )

                    "R" -> references[f[1].toLong()] = ReferenceSnap(
                        f[1].toLong(), f[2], f[3].toLong(),
                        f[4].toLongOrNull(), f[5].toBoolean(), f[6].toInt(), f[7].toInt(),
                        f.getOrNull(8)?.toLongOrNull() // absent dans les anciens fichiers
                    )

                    else -> error("Ligne invalide : $line")
                }
            }
            return MetamodelSnapshot(classes, attributes, references)
        }
    }
}
