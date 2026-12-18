package geodes.sms.nmf.evolution.pipeline

import geodes.sms.neo4j.io.controllers.IGraphManager
import geodes.sms.nmf.evolution.dsl2.CreateOp
import geodes.sms.nmf.evolution.dsl2.DeleteOp
import geodes.sms.nmf.evolution.dsl2.Property
import geodes.sms.nmf.evolution.dsl2.ReferenceElem
import geodes.sms.nmf.evolution.dsl2.RenameOp
import geodes.sms.nmf.evolution.dsl2.UpdateOp

/**
 * Migration des instances quand une référence du métamodèle change. [assess] décide (SAFE, NEEDS_DECISION, REJECTED),
 * [apply] modifie le modèle. Le but est la conformité STRICTE : ce qui ne peut pas être réparé sans inventer des données
 * est refusé, ce qui perd des données est soumis à l'utilisateur.
 *
 * Règle du projet : les ÉCRITURES passent par l'API NeoMF chaque fois qu'elle suffit. Le Cypher ([ModelGraph]) sert
 * aux lectures qui comptent ou parcourent (l'API n'a pas d'agrégat) et à ce que l'API ne sait pas faire :
 * renommer le type d'une relation, changer la propriété containment d'une arête.
 *
 * Opérations : renommer, supprimer, créer, changer les bornes, changer la cible, changer le containment, changer l'opposée
 * (voir docs/plan-references.md pour la règle de chacune). Le contexte du métamodèle (cible, bornes, opposée) est dans [Step.ref].
 */
class ReferenceMigrator(private val graph: ModelGraph) {

    fun assess(step: Step, e: ReferenceElem): Assessment {
        val ctx = step.ref ?: RefContext()
        return when (val op = e.op) {
            is RenameOp -> assessRename(step, e, op)
            is DeleteOp -> assessDelete(step, e)
            is CreateOp -> assessCreate(step, e, op, ctx)
            is UpdateOp -> when (op.property) {
                Property.UPPER_BOUND -> assessUpper(step, e, op, ctx)
                Property.LOWER_BOUND -> assessLower(step, e, op, ctx)
                Property.TARGET -> assessTarget(step, e, op, ctx)
                Property.CONTAINMENT -> assessContainment(step, e, op)
                Property.OPPOSITE -> assessOpposite(step, e, op, ctx)
                else -> Assessment(Verdict.REJECTED, "change of ${op.property} on reference ${e.cls}.${e.name}: not supported")
            }
        }
    }

    fun apply(step: Step, e: ReferenceElem, db: IGraphManager, decision: Decision) {
        val ctx = step.ref ?: RefContext()
        when (val op = e.op) {
            is RenameOp ->
                if (ctx.containment) {
                    db.saveChanges()                                   // l'écriture Cypher contourne le tampon de l'API
                    graph.renameEdges(e.name, op.to, step.labels)
                    db.clearCache()                                    // le cache de l'API connaît encore l'ancien type
                } else relink(db, e.name, step.labels, containment = false, newType = op.to)
            is DeleteOp -> relink(db, e.name, step.labels, ctx.containment, newType = null)
            is CreateOp -> if (fills(decision)) fill(db, e, step.labels, ctx, decision, graph.nodesBelow(e.name, step.labels, op.lowerBound))
            is UpdateOp -> when (op.property) {
                Property.LOWER_BOUND -> if (fills(decision)) fill(db, e, step.labels, ctx, decision, graph.nodesBelow(e.name, step.labels, ctx.lowerBound))
                Property.TARGET -> relink(db, e.name, step.labels, ctx.containment, newType = null) { it.endLabel !in ctx.targetLabels }
                Property.CONTAINMENT -> {
                    db.saveChanges()
                    graph.setContainment(e.name, step.labels, ctx.containment)
                    db.clearCache()
                }
                Property.OPPOSITE -> if (ctx.oppositeName != null) mirror(db, e.name, step.labels, ctx.oppositeName, ctx.oppositeLabels)
                // UPPER_BOUND (relâcher ou resserrer sans dépassement) et retrait d'opposée : rien dans le modèle
                else -> {}
            }
        }
    }

    // ------------------------------------------------------------------ renommage
    // Renommer une référence = changer le type de ses arêtes. Refusé si des arêtes du nouveau nom existent déjà depuis ces labels :
    // elles se mélangeraient aux anciennes et deux références distinctes deviendraient indiscernables.
    private fun assessRename(step: Step, e: ReferenceElem, op: RenameOp): Assessment {
        val clash = graph.countEdges(op.to, step.labels)
        if (clash > 0) return Assessment(Verdict.REJECTED,
            "$clash link(s) named ${op.to} already start from ${step.labels}: renaming ${e.name} would mix them")
        return Assessment(Verdict.SAFE, "${graph.countEdges(e.name, step.labels)} link(s): ${e.name} becomes ${op.to}")
    }

    // ------------------------------------------------------------------ suppression
    // - aucune arête : rien à perdre ;
    // - non containment : les liens sont perdus, les objets reliés restent : décision de l'utilisateur ;
    // - containment : les objets contenus sont supprimés avec tout ce qu'ils contiennent. On les compte, on vérifie que le reste
    //   du modèle reste conforme (une référence obligatoire ailleurs ne doit pas tomber sous son minimum), puis l'utilisateur décide.
    private fun assessDelete(step: Step, e: ReferenceElem): Assessment {
        val ctx = step.ref ?: RefContext()
        val links = graph.countEdges(e.name, step.labels)
        if (links == 0L) return Assessment(Verdict.SAFE, "no link of ${e.name} to lose")
        if (!ctx.containment) return Assessment(Verdict.NEEDS_DECISION,
            "$links link(s) of ${e.name} will be removed (the objects they link stay)", listOf(Choice.APPLY, Choice.REJECT))
        return containmentLoss(e, "$links link(s) of ${e.name} will be removed", graph.containedSubtree(e.name, step.labels), ctx)
    }

    /** Suppression d'un sous-arbre : REJECTED si elle casse une référence obligatoire ailleurs, sinon l'utilisateur décide en connaissant le décompte. */
    private fun containmentLoss(e: ReferenceElem, what: String, removed: List<Pair<Long, String>>, ctx: RefContext): Assessment {
        val removedIds = removed.map { it.first }
        val broken = graph.brokenMandatory(ctx.mandatoryRefs, removedIds)
        if (broken.isNotEmpty()) return Assessment(Verdict.REJECTED,
            "$what and deletes ${removedIds.size} node(s), which would break the model: ${broken.joinToString("; ")}")
        val byLabel = removed.groupingBy { it.second }.eachCount().entries.joinToString(", ") { "${it.value} ${it.key}" }
        return Assessment(Verdict.NEEDS_DECISION,
            "$what and the ${removedIds.size} node(s) they contain will be DELETED with everything they contain ($byLabel)${ClassMigrator.lostLinks(graph, removedIds)}",
            listOf(Choice.APPLY, Choice.REJECT))
    }

    // ------------------------------------------------------------------ création
    // lowerBound 0 ou aucune instance : rien à faire. Sinon chaque instance doit recevoir au moins lowerBound liens : l'utilisateur choisit.
    private fun assessCreate(step: Step, e: ReferenceElem, op: CreateOp, ctx: RefContext): Assessment {
        if (op.lowerBound == 0) return Assessment(Verdict.SAFE, "optional reference: no link needed")
        // Les degrés réels : des arêtes de ce type peuvent déjà exister (créées par l'opposée), même si la référence est neuve
        val deficient = graph.nodesBelow(e.name, step.labels, op.lowerBound)
        if (deficient.isEmpty()) return Assessment(Verdict.SAFE, "no instance of ${step.labels} lacks ${e.name}")
        return needsLinks(e, ctx, deficient, "${deficient.size} instance(s) of ${e.cls} would have fewer than ${op.lowerBound} ${e.name}")
    }

    /**
     * [deficient] = les nœuds (id, label, nombre d'arêtes actuel) qui n'atteignent pas ctx.lowerBound.
     * - CREATE_TARGETS : une nouvelle cible par lien manquant, avec des valeurs par défaut ; interdit si la cible est abstraite
     *   ou a elle-même une référence obligatoire (la cible créée ne serait pas conforme) ;
     * - LINK_TO_EXISTING : relier à des instances existantes ; impossible pour un containment (une cible n'a qu'un conteneur).
     */
    private fun needsLinks(e: ReferenceElem, ctx: RefContext, deficient: List<Triple<Long, String, Int>>, what: String): Assessment {
        val need = deficient.maxOf { ctx.lowerBound - it.third }
        val target = ctx.targetLabels.firstOrNull() ?: return Assessment(Verdict.REJECTED, "$what, and the reference has no target class")
        // Le miroir d'une cible créée donne UN lien à l'opposée : elle n'est conforme que si son minimum est au plus 1
        val blockers = ctx.mandatoryRefs.filter { target in it.ownerLabels && it.name != ctx.oppositeName }
        val cannotCreate = when {
            ctx.targetAbstract -> "$target is abstract"
            blockers.isNotEmpty() -> "$target has its own mandatory reference(s) ${blockers.joinToString { it.name }}"
            ctx.oppositeName != null && ctx.oppositeLowerBound > 1 -> "the opposite ${ctx.oppositeName} needs ${ctx.oppositeLowerBound} link(s)"
            ctx.oppositeContainment -> "the opposite ${ctx.oppositeName} is a containment: its mirror link would have to be one"
            else -> null
        }
        val candidates = if (ctx.containment) emptyList() else graph.candidates(ctx.targetLabels, 10)
        val existing = if (ctx.containment) 0L else graph.countNodes(ctx.targetLabels)
        val canLink = existing >= need && !ctx.oppositeContainment && (ctx.oppositeName == null || ctx.oppositeUpperBound < 0)

        val options = mutableListOf<Choice>()
        if (cannotCreate == null) options += Choice.CREATE_TARGETS
        if (canLink) options += Choice.LINK_TO_EXISTING
        if (options.isEmpty()) return Assessment(Verdict.REJECTED,
            "$what: cannot create $target instances ($cannotCreate) and cannot link existing ones (${
                if (ctx.containment) "a containment target has a single container" else "$existing existing, $need needed"})")
        options += Choice.REJECT
        val hint = candidates.joinToString { "${it.first}:${it.second} ${it.third}".trim() }
        return Assessment(Verdict.NEEDS_DECISION,
            "$what. CREATE_TARGETS: $need new $target per node with default values; " +
                "LINK_TO_EXISTING: link existing $target instance(s)${if (hint.isNotEmpty()) " (id:label name, e.g. $hint)" else ""}",
            options, candidates.take(need).joinToString(",") { it.first.toString() }.ifEmpty { null })
    }

    /** Vrai si la décision demande d'écrire des liens (APPLY = l'étape était SAFE, rien à remplir). */
    private fun fills(decision: Decision) = decision.choice == Choice.CREATE_TARGETS || decision.choice == Choice.LINK_TO_EXISTING

    /**
     * Remplit les nœuds de [deficient] jusqu'à ctx.lowerBound liens, selon le choix. Écrit par l'API, un nœud source à la fois.
     * Pour LINK_TO_EXISTING tout est validé AVANT la première écriture (IllegalArgumentException : l'étape est alors rejetée, rien n'est écrit).
     */
    private fun fill(db: IGraphManager, e: ReferenceElem, labels: List<String>, ctx: RefContext, decision: Decision, deficient: List<Triple<Long, String, Int>>) {
        val existingIds = decision.value?.split(",")?.mapNotNull { it.trim().toLongOrNull() }.orEmpty().distinct()
        val alreadyLinked = if (decision.choice == Choice.LINK_TO_EXISTING) {
            for (id in existingIds) require(graph.nodeLabel(id) in ctx.targetLabels) { "node $id is not an instance of ${ctx.targetLabels}" }
            graph.links(e.name, labels).groupBy({ it.startId }, { it.endId })
        } else emptyMap()
        if (decision.choice == Choice.LINK_TO_EXISTING) for ((id, _, degree) in deficient) {
            val need = ctx.lowerBound - degree
            val usable = existingIds.count { it !in alreadyLinked[id].orEmpty() }
            require(usable >= need) { "node $id needs $need more link(s) but only $usable distinct existing target(s) were given" }
        }
        for ((sourceId, sourceLabel, degree) in deficient) {
            val need = ctx.lowerBound - degree
            when (decision.choice) {
                Choice.CREATE_TARGETS -> repeat(need) { createTarget(db, sourceId, sourceLabel, e.name, ctx) }
                Choice.LINK_TO_EXISTING -> existingIds.filter { it !in alreadyLinked[sourceId].orEmpty() }.take(need)
                    .forEach { connect(db, sourceId, sourceLabel, e.name, it, graph.nodeLabel(it)!!, ctx.oppositeName) }
                else -> error("Choice ${decision.choice} cannot fill ${e.name}")
            }
            db.saveChanges()
        }
    }

    /** Une nouvelle cible pour [sourceId] : enfant (containment) ou nœud libre relié (sinon), attributs obligatoires à leur valeur par défaut, miroir si la référence a une opposée. */
    private fun createTarget(db: IGraphManager, sourceId: Long, sourceLabel: String, refName: String, ctx: RefContext) {
        val source = db.loadNode(sourceId, sourceLabel)
        val label = ctx.targetLabels.first()
        val target = if (ctx.containment) source.createChild(refName, label)
        else db.createNode(label).also { source.createOutRef(refName, it) }
        for ((name, type) in ctx.targetAttributes) EcoreValues.putAny(target, name, EcoreValues.convert(EcoreValues.defaultFor(type), type) ?: EcoreValues.defaultFor(type))
        ctx.oppositeName?.let { target.createOutRef(it, source) }
    }

    /** Relie [fromId] à [toId] par une arête [type] ; avec [mirrorType], crée aussi l'arête inverse. */
    private fun connect(db: IGraphManager, fromId: Long, fromLabel: String, type: String, toId: Long, toLabel: String, mirrorType: String? = null) {
        val from = db.loadNode(fromId, fromLabel)
        val to = if (toId == fromId) from else db.loadNode(toId, toLabel) // charger un nœud détache le contrôleur déjà chargé du même id
        from.createOutRef(type, to)
        mirrorType?.let { to.createOutRef(it, from) }
    }

    // ------------------------------------------------------------------ bornes
    // Resserrer upperBound : si un nœud dépasse, aucun choix ne conserve la conformité sans choisir lesquels des liens perdre
    // et sans que le métamodèle le demande : REJECTED. Relâcher : SAFE.
    private fun assessUpper(step: Step, e: ReferenceElem, op: UpdateOp, ctx: RefContext): Assessment {
        val to = ctx.upperBound
        val from = op.from?.toIntOrNull() ?: 1
        val tightening = to >= 0 && (from < 0 || from > to)
        if (!tightening) return Assessment(Verdict.SAFE, "upper bound relaxed: no instance can break it")
        val tooMany = graph.degreeViolations(e.name, step.labels, 0, to).second
        return if (tooMany == 0L) Assessment(Verdict.SAFE, "no node has more than $to ${e.name}")
        else Assessment(Verdict.REJECTED,
            "breaking change: $tooMany node(s) have more than $to ${e.name}. The model cannot satisfy the new upper bound " +
                "and the metamodel and its instances would no longer match: refused")
    }

    // Relever lowerBound : même question que la création, pour les nœuds qui sont sous le nouveau minimum.
    private fun assessLower(step: Step, e: ReferenceElem, op: UpdateOp, ctx: RefContext): Assessment {
        if (ctx.lowerBound <= (op.from?.toIntOrNull() ?: 0)) return Assessment(Verdict.SAFE, "lower bound relaxed: no instance can break it")
        val below = graph.nodesBelow(e.name, step.labels, ctx.lowerBound)
        if (below.isEmpty()) return Assessment(Verdict.SAFE, "every node already has at least ${ctx.lowerBound} ${e.name}")
        return needsLinks(e, ctx, below, "${below.size} node(s) would have fewer than ${ctx.lowerBound} ${e.name}")
    }

    // ------------------------------------------------------------------ cible
    // Les arêtes qui arrivent déjà sur la nouvelle cible (ou une de ses sous-classes) restent. Les autres sont supprimées (et leurs
    // sous-arbres, pour un containment) : décision de l'utilisateur, sauf si cela casse une borne : REJECTED.
    private fun assessTarget(step: Step, e: ReferenceElem, op: UpdateOp, ctx: RefContext): Assessment {
        if (ctx.oppositeName != null) return Assessment(Verdict.REJECTED,
            "change of target of ${e.cls}.${e.name}, which has the opposite ${ctx.oppositeName}: not supported")
        val wrong = graph.wrongTargetLinks(e.name, step.labels, ctx.targetLabels)
        if (wrong.isEmpty()) return Assessment(Verdict.SAFE, "every link of ${e.name} already points to ${op.to}")
        val what = "${wrong.size} link(s) of ${e.name} do not point to ${op.to} and will be removed"
        if (ctx.containment) return containmentLoss(e, what, graph.containedFrom(wrong.map { it.endId }.distinct()), ctx)
        val below = graph.countBelowAfterRemoval(e.name, step.labels, ctx.targetLabels, ctx.lowerBound)
        if (below > 0) return Assessment(Verdict.REJECTED, "$what, which would leave $below node(s) with fewer than ${ctx.lowerBound} ${e.name}")
        return Assessment(Verdict.NEEDS_DECISION, what, listOf(Choice.APPLY, Choice.REJECT))
    }

    // ------------------------------------------------------------------ containment
    // false -> true : chaque cible aurait un seul conteneur et rien ne se contiendrait soi-même, sinon REJECTED.
    // true -> false : les liens restent, mais les cibles ne seront plus supprimées avec leur source.
    private fun assessContainment(step: Step, e: ReferenceElem, op: UpdateOp): Assessment {
        val links = graph.countEdges(e.name, step.labels)
        if (op.to.toBoolean()) {
            val conflicts = graph.containmentConflicts(e.name, step.labels)
            return if (conflicts > 0) Assessment(Verdict.REJECTED,
                "$conflicts link(s) of ${e.name} cannot become containment: their target would have two containers or contain itself")
            else Assessment(Verdict.SAFE, "$links link(s) of ${e.name} become containment")
        }
        return Assessment(Verdict.SAFE, "$links link(s) of ${e.name} stop being containment: their targets are no longer deleted with their source")
    }

    // ------------------------------------------------------------------ opposée
    // Une opposée = deux arêtes miroirs. Ajouter ou changer l'opposée : créer les arêtes miroirs manquantes, si les bornes des deux
    // références le permettent. Retirer l'opposée : les arêtes restent. Les arêtes miroirs qui devraient être des containment ne sont pas créées (REJECTED).
    private fun assessOpposite(step: Step, e: ReferenceElem, op: UpdateOp, ctx: RefContext): Assessment {
        val opposite = ctx.oppositeName ?: return Assessment(Verdict.SAFE, "opposite removed: the links stay as they are")
        val forward = graph.missingMirrors(e.name, step.labels, opposite).size       // créeront des arêtes de type [opposite]
        val backward = graph.missingMirrors(opposite, ctx.oppositeLabels, e.name).size // créeront des arêtes de type [e.name]
        val missing = forward + backward
        if (missing == 0) return Assessment(Verdict.SAFE, "every link of ${e.name} already has its mirror link $opposite")
        if ((forward > 0 && ctx.oppositeContainment) || (backward > 0 && ctx.containment)) return Assessment(Verdict.REJECTED,
            "$missing mirror link(s) would have to be containment links: creating them is not supported")
        val tooMany = graph.mirrorViolations(e.name, step.labels, 0, ctx.upperBound, opposite, ctx.oppositeLabels).second
        val tooManyOpposite = graph.mirrorViolations(opposite, ctx.oppositeLabels, 0, ctx.oppositeUpperBound, e.name, step.labels).second
        if (tooMany + tooManyOpposite > 0) return Assessment(Verdict.REJECTED,
            "mirror links would exceed an upper bound ($tooMany node(s) for ${e.name}, $tooManyOpposite for $opposite): refused")
        return Assessment(Verdict.SAFE, "$missing mirror link(s) will be created between ${e.name} and $opposite")
    }

    /** Crée, dans les deux sens, les arêtes miroirs manquantes entre [name] et [opposite]. */
    private fun mirror(db: IGraphManager, name: String, labels: List<String>, opposite: String, oppositeLabels: List<String>) {
        for (l in graph.missingMirrors(name, labels, opposite)) {
            connect(db, l.endId, l.endLabel, opposite, l.startId, l.startLabel); db.saveChanges()
        }
        for (l in graph.missingMirrors(opposite, oppositeLabels, name)) {
            connect(db, l.endId, l.endLabel, name, l.startId, l.startLabel); db.saveChanges()
        }
    }

    // ------------------------------------------------------------------ écriture par l'API
    /**
     * Pour chaque arête [type] qui part d'un nœud de [labels] et que [drop] accepte : la supprime (containment : supprime aussi
     * l'objet contenu et son sous-arbre) et, si [newType] est donné, la recrée sous ce type (référence non containment seulement).
     *
     * Les arêtes viennent de [ModelGraph.links] (une lecture Cypher voit aussi les boucles "a -> a", que loadOutConnectedNodes ne voit pas).
     * Charger un nœud détache le contrôleur déjà chargé du même identifiant : chaque source est chargée une fois, et une arrivée
     * qui est la source elle-même réutilise son contrôleur.
     */
    private fun relink(
        db: IGraphManager, type: String, labels: List<String>, containment: Boolean, newType: String?,
        drop: (Link) -> Boolean = { true }
    ) {
        for ((sourceId, links) in graph.links(type, labels).groupBy { it.startId }) {
            val source = db.loadNode(sourceId, links.first().startLabel)
            for (link in links.filter(drop)) {
                val end = if (link.endId == sourceId) source else db.loadNode(link.endId, link.endLabel)
                if (containment) source.removeChild(type, end) else source.removeOutRef(type, end)
                if (newType != null) source.createOutRef(newType, end)
            }
        }
    }
}
