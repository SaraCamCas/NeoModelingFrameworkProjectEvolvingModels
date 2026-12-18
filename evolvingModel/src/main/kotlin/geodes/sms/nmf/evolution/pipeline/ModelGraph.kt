package geodes.sms.nmf.evolution.pipeline

import geodes.sms.neo4j.io.controllers.IGraphManager

/** Une arête du modèle : de [startId] (label [startLabel]) vers [endId] (label [endLabel]). */
data class Link(val startId: Long, val startLabel: String, val endId: Long, val endLabel: String)

/**
 * Accès Cypher au modèle, par la connexion (et donc la transaction) du [IGraphManager] donné. Il sert à ce que l'API objet (IGraphManager) ne fait pas : les lectures qui comptent ou
 * parcourent (pas d'agrégat dans l'API), et les écritures qu'elle ne sait pas faire (renommer le type d'une relation,
 * changer la propriété containment d'une arête).
 * Les autres écritures passent par l'API (voir [ReferenceMigrator]).
 *
 * Une arête = une relation dont le TYPE est le nom de la référence. On filtre toujours sur le label du nœud de départ
 * (la classe propriétaire et ses sous-classes) : deux classes sans lien peuvent avoir une référence de même nom.
 *
 * [ownsDb] : ce ModelGraph a ouvert la connexion, close() la ferme.
 * Une écriture ici contourne le cache de l'API : appeler saveChanges() AVANT et clearCache() APRÈS sur le IGraphManager.
 */
class ModelGraph(private val db: IGraphManager, private val ownsDb: Boolean = false) : AutoCloseable {

    // ================================================================== nœuds
    /**
     * Les noms de classe qu'un label ne permet pas de distinguer : portés par plusieurs EClass de la base, ou par une EClass
     * absente de [current] (un autre métamodèle). [current] : le métamodèle tel qu'il est dans la base.
     */
    fun sharedClassNames(current: MetamodelSnapshot): Set<String> {
        val here = current.classes.values.map { it.name }.toSet()
        return read("MATCH (c:EClass) WHERE c.name IS NOT NULL RETURN c.name AS name, count(c) AS n") { it.text("name") to it.long("n") }
            .filter { (name, n) -> n > 1 || name !in here }.map { it.first }.toSet()
    }

    /** Nombre de nœuds dont le label est dans [labels]. */
    fun countNodes(labels: List<String>): Long =
        count("MATCH (n) WHERE labels(n)[0] IN \$labels RETURN count(n)", mapOf("labels" to labels))

    /** Les nœuds (id, label) dont le label est dans [labels]. */
    fun nodesOf(labels: List<String>): List<Pair<Long, String>> =
        read("MATCH (n) WHERE labels(n)[0] IN \$labels RETURN id(n) AS id, labels(n)[0] AS label ORDER BY id",
            mapOf("labels" to labels)) { it.long("id") to it.text("label") }

    /** Le label d'un nœud, null s'il n'existe pas. */
    fun nodeLabel(id: Long): String? =
        read("MATCH (n) WHERE id(n) = \$id RETURN labels(n)[0] AS label", mapOf("id" to id)) { it.text("label") }.firstOrNull()

    /** Jusqu'à [limit] nœuds (id, label, texte : leur name ou title) pour proposer une cible à l'utilisateur. */
    fun candidates(labels: List<String>, limit: Int): List<Triple<Long, String, String>> =
        read("MATCH (n) WHERE labels(n)[0] IN \$labels" +
            " RETURN id(n) AS id, labels(n)[0] AS label, coalesce(toString(n.name), toString(n.title), '') AS text ORDER BY id LIMIT \$limit",
            mapOf("labels" to labels, "limit" to limit)) { Triple(it.long("id"), it.text("label"), it.text("text")) }

    /**
     * Les nœuds (id, label) qui disparaîtraient avec la suppression de [ids] : ces nœuds et, récursivement, tout ce qu'ils contiennent.
     * Même parcours (arêtes containment) que la suppression de l'API.
     */
    fun containedFrom(ids: List<Long>): List<Pair<Long, String>> =
        if (ids.isEmpty()) emptyList()
        else read("MATCH (r) WHERE id(r) IN \$ids MATCH (r)-[*0..{containment:true}]->(d) RETURN DISTINCT id(d) AS id, labels(d)[0] AS label",
            mapOf("ids" to ids)) { it.long("id") to it.text("label") }

    /** Les liens (non containment) qui arrivent sur les nœuds de [removedIds] depuis des nœuds qui restent : ils disparaissent avec eux. */
    fun incomingLinks(removedIds: List<Long>): Long =
        if (removedIds.isEmpty()) 0
        else count("MATCH (x)-[r]->(y) WHERE id(y) IN \$removed AND NOT id(x) IN \$removed AND coalesce(r.containment, false) = false" +
            " AND NOT labels(x)[0] IN ['EReference', 'EClass'] RETURN count(r)", mapOf("removed" to removedIds))

    // ================================================================== arêtes d'une référence
    /** Nombre d'arêtes de type [type] qui partent d'un nœud dont le label est dans [sourceLabels]. */
    fun countEdges(type: String, sourceLabels: List<String>): Long =
        count("MATCH (n)-[r:${quote(type)}]->() WHERE labels(n)[0] IN \$labels RETURN count(r)", mapOf("labels" to sourceLabels))

    /** Les arêtes de type [type] qui partent d'un nœud dont le label est dans [sourceLabels]. */
    fun links(type: String, sourceLabels: List<String>): List<Link> =
        read("MATCH (s)-[:${quote(type)}]->(e) WHERE labels(s)[0] IN \$labels" +
            " RETURN id(s) AS sid, labels(s)[0] AS sl, id(e) AS eid, labels(e)[0] AS el ORDER BY sid, eid",
            mapOf("labels" to sourceLabels)) { link(it) }

    /** Les arêtes de type [type] dont le nœud d'arrivée n'a pas un label de [validTargetLabels]. */
    fun wrongTargetLinks(type: String, sourceLabels: List<String>, validTargetLabels: List<String>): List<Link> =
        read("MATCH (s)-[:${quote(type)}]->(e) WHERE labels(s)[0] IN \$labels AND NOT labels(e)[0] IN \$valid" +
            " RETURN id(s) AS sid, labels(s)[0] AS sl, id(e) AS eid, labels(e)[0] AS el ORDER BY sid, eid",
            mapOf("labels" to sourceLabels, "valid" to validTargetLabels)) { link(it) }

    /** Les nœuds (id, label, nombre d'arêtes) de [labels] qui ont moins de [lower] arêtes de type [type]. */
    fun nodesBelow(type: String, labels: List<String>, lower: Int): List<Triple<Long, String, Int>> =
        read("MATCH (x) WHERE labels(x)[0] IN \$labels OPTIONAL MATCH (x)-[r:${quote(type)}]->()" +
            " WITH x, count(r) AS degree WHERE degree < \$lower RETURN id(x) AS id, labels(x)[0] AS label, degree ORDER BY id",
            mapOf("labels" to labels, "lower" to lower)) { Triple(it.long("id"), it.text("label"), it.long("degree").toInt()) }

    /** (nœuds sous le minimum, nœuds au-dessus du maximum) pour les arêtes [type] des nœuds de [labels] ; upper = -1 : pas de maximum. */
    fun degreeViolations(type: String, labels: List<String>, lower: Int, upper: Int): Pair<Long, Long> =
        read("MATCH (x) WHERE labels(x)[0] IN \$labels OPTIONAL MATCH (x)-[r:${quote(type)}]->() WITH x, count(r) AS degree" +
            " RETURN count(CASE WHEN degree < \$lower THEN 1 END) AS tooFew," +
            " count(CASE WHEN \$upper >= 0 AND degree > \$upper THEN 1 END) AS tooMany",
            mapOf("labels" to labels, "lower" to lower, "upper" to upper)) { it.long("tooFew") to it.long("tooMany") }.single()

    /** Nombre de nœuds de [labels] qui auraient moins de [lower] arêtes [type] si on ne gardait que celles qui arrivent sur [validTargetLabels]. */
    fun countBelowAfterRemoval(type: String, labels: List<String>, validTargetLabels: List<String>, lower: Int): Long =
        count("MATCH (x) WHERE labels(x)[0] IN \$labels OPTIONAL MATCH (x)-[r:${quote(type)}]->(y) WHERE labels(y)[0] IN \$valid" +
            " WITH x, count(r) AS degree WHERE degree < \$lower RETURN count(x)",
            mapOf("labels" to labels, "valid" to validTargetLabels, "lower" to lower))

    /**
     * Pour chaque référence obligatoire de [refs] : les nœuds qui RESTENT et qui passeraient sous le minimum À CAUSE de la disparition
     * de [removedIds] (leurs arêtes vers ces nœuds partent avec eux). Un nœud déjà sous le minimum avant, ou une référence qui
     * n'existe pas encore dans le modèle, ne comptent pas. Renvoie un message par référence qui serait cassée.
     */
    fun brokenMandatory(refs: List<MandatoryRef>, removedIds: List<Long>): List<String> = refs.mapNotNull { m ->
        val n = count("MATCH (x) WHERE labels(x)[0] IN \$labels AND NOT id(x) IN \$removed" +
            " OPTIONAL MATCH (x)-[r:${quote(m.name)}]->(y)" +
            " WITH x, count(r) AS before, count(CASE WHEN y IS NOT NULL AND NOT id(y) IN \$removed THEN 1 END) AS after" +
            " WHERE before >= \$lower AND after < \$lower RETURN count(x)",
            mapOf("labels" to m.ownerLabels, "removed" to removedIds, "lower" to m.lowerBound))
        if (n > 0) "$n node(s) would have fewer than ${m.lowerBound} ${m.name}" else null
    }

    /**
     * Les nœuds qui disparaîtraient avec la suppression des cibles des arêtes containment [type] :
     * ces cibles et, récursivement, tout ce qu'elles contiennent.
     */
    fun containedSubtree(type: String, sourceLabels: List<String>): List<Pair<Long, String>> =
        containedFrom(links(type, sourceLabels).map { it.endId }.distinct())

    // ================================================================== containment
    /** Nombre de cibles qui auraient deux conteneurs, plus nombre d'arêtes qui créeraient un cycle, si ces arêtes devenaient containment. */
    fun containmentConflicts(type: String, sourceLabels: List<String>): Long {
        val params = mapOf("labels" to sourceLabels, "t" to type)
        val twoContainers = count("MATCH (s)-[:${quote(type)}]->(e) WHERE labels(s)[0] IN \$labels WITH e, count(*) AS viaThis" +
            " OPTIONAL MATCH (c)-[k]->(e) WHERE k.containment = true AND NOT (type(k) = \$t AND labels(c)[0] IN \$labels)" +
            " WITH e, viaThis, count(k) AS others WHERE viaThis + others > 1 RETURN count(e)", params)
        // Un cycle passe par des arêtes déjà containment ET par les arêtes de cette référence, qui vont le devenir
        val cycles = count("MATCH (s)-[:${quote(type)}]->(e) WHERE labels(s)[0] IN \$labels" +
            " MATCH (e)-[rels*0..]->(s) WHERE all(x IN rels WHERE x.containment = true OR (type(x) = \$t AND labels(startNode(x))[0] IN \$labels))" +
            " RETURN count(DISTINCT [id(s), id(e)])", params)
        return twoContainers + cycles
    }

    /** Met la propriété containment de ces arêtes à [value]. */
    fun setContainment(type: String, sourceLabels: List<String>, value: Boolean): Long =
        write("MATCH (s)-[r:${quote(type)}]->() WHERE labels(s)[0] IN \$labels SET r.containment = \$value RETURN count(r)",
            mapOf("labels" to sourceLabels, "value" to value))

    // ================================================================== opposées (deux arêtes miroirs)
    /** Les arêtes [type] des nœuds de [sourceLabels] dont l'arête miroir [mirrorType] (en sens inverse) n'existe pas. */
    fun missingMirrors(type: String, sourceLabels: List<String>, mirrorType: String): List<Link> =
        read("MATCH (s)-[:${quote(type)}]->(e) WHERE labels(s)[0] IN \$labels AND NOT (e)-[:${quote(mirrorType)}]->(s)" +
            " RETURN id(s) AS sid, labels(s)[0] AS sl, id(e) AS eid, labels(e)[0] AS el ORDER BY sid, eid",
            mapOf("labels" to sourceLabels)) { link(it) }

    /**
     * Comme [degreeViolations], mais pour le nombre de nœuds liés APRÈS avoir créé les arêtes miroirs manquantes :
     * un nœud x est lié à y si x -type-> y ou si y -mirrorType-> x (y ayant un label de [mirrorLabels]).
     */
    fun mirrorViolations(type: String, labels: List<String>, lower: Int, upper: Int, mirrorType: String, mirrorLabels: List<String>): Pair<Long, Long> =
        read("MATCH (x) WHERE labels(x)[0] IN \$labels OPTIONAL MATCH (x)-[:${quote(type)}]->(a)" +
            " WITH x, collect(DISTINCT a) AS forward" +
            " OPTIONAL MATCH (b)-[:${quote(mirrorType)}]->(x) WHERE labels(b)[0] IN \$mirrorLabels" +
            " WITH x, forward, collect(DISTINCT b) AS backward" +
            " WITH x, size(forward + [n IN backward WHERE NOT n IN forward]) AS degree" +
            " RETURN count(CASE WHEN degree < \$lower THEN 1 END) AS tooFew," +
            " count(CASE WHEN \$upper >= 0 AND degree > \$upper THEN 1 END) AS tooMany",
            mapOf("labels" to labels, "mirrorLabels" to mirrorLabels, "lower" to lower, "upper" to upper)) {
            it.long("tooFew") to it.long("tooMany")
        }.single()

    // ================================================================== écritures que l'API ne sait pas faire
    /** Change le type de ces arêtes de [from] vers [to] ; leurs propriétés (containment) sont conservées. Renvoie le nombre d'arêtes. */
    fun renameEdges(from: String, to: String, sourceLabels: List<String>): Long =
        write(
            "MATCH (n)-[r:${quote(from)}]->() WHERE labels(n)[0] IN \$labels" +
                " CALL apoc.refactor.setType(r, \$to) YIELD output RETURN count(output)",
            mapOf("labels" to sourceLabels, "to" to to)
        )

    /** Une lecture libre qui renvoie un nombre : sert aux vérifications des tests (RefLab), pas à la migration. */
    fun scalar(cypher: String, params: Map<String, Any?> = emptyMap()): Long = count(cypher, params)

    /** Texte pour l'affichage : le nombre de nœuds par label, puis chaque arête (A -type-> B, [C] = containment). */
    fun describe(labels: List<String>): List<String> {
        val params = mapOf("labels" to labels)
        val nodes = read("MATCH (n) WHERE labels(n)[0] IN \$labels RETURN labels(n)[0] AS l, count(n) AS c ORDER BY l", params) {
            "${it.long("c")} ${it.text("l")}"
        }
        val edges = read("MATCH (a)-[r]->(b) WHERE labels(a)[0] IN \$labels" +
            " RETURN labels(a)[0] + ' ' + coalesce(toString(a.name), toString(a.title), '#' + toString(id(a))) AS a, type(r) AS t," +
            " coalesce(r.containment, false) AS c, labels(b)[0] + ' ' + coalesce(toString(b.name), toString(b.title), '#' + toString(id(b))) AS b" +
            " ORDER BY a, t, b", params) { "(${it.text("a")}) -${it.text("t")}${if (it["c"] == true) " [C]" else ""}-> (${it.text("b")})" }
        return listOf("nodes: " + nodes.joinToString(", ").ifEmpty { "none" }) + edges
    }

    // ================================================================== requêtes de base
    private fun link(r: Map<String, Any?>) = Link(r.long("sid"), r.text("sl"), r.long("eid"), r.text("el"))

    private fun Map<String, Any?>.long(key: String) = (getValue(key) as Number).toLong()
    private fun Map<String, Any?>.text(key: String) = getValue(key) as String

    private fun <T> read(cypher: String, params: Map<String, Any?> = emptyMap(), map: (Map<String, Any?>) -> T): List<T> =
        db.query(cypher, params).map(map)

    /** Une requête qui renvoie un seul nombre (première colonne de la première ligne) ; 0 s'il n'y a aucune ligne. */
    private fun count(cypher: String, params: Map<String, Any?> = emptyMap()): Long =
        read(cypher, params) { (it.values.first() as Number).toLong() }.firstOrNull() ?: 0L

    /** Exécute une écriture dans une transaction. Convention : la requête finit par RETURN count(...) ; on renvoie ce nombre. */
    private fun write(cypher: String, params: Map<String, Any?> = emptyMap()): Long = count(cypher, params)

    /** Un nom de type de relation ne peut pas être passé en paramètre Cypher : on l'entoure d'accents graves. */
    internal fun quote(name: String) = "`" + name.replace("`", "``") + "`"

    override fun close() {
        if (ownsDb) db.close()
    }

    companion object {
        /** Les identifiants de connexion du projet (module config). */
        fun fromCredentials() = ModelGraph(IGraphManager.getDefaultManager(DBCredentials.dbUri, DBCredentials.username, DBCredentials.password), ownsDb = true)
    }
}
