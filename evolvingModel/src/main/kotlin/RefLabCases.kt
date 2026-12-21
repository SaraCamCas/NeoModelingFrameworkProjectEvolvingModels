import geodes.sms.nmf.evolution.pipeline.Choice
import geodes.sms.nmf.evolution.pipeline.Conformity

/*
 * Les cas du RefLab. État initial (MindMap + modèle "Trip") :
 *
 *   Trip:MindMap -centralTopic-> Central:CentralTopic -mainTopics-> Destinations:MainTopic -subTopics-> Quebec, Montreal:SubTopic
 *                                                     -mainTopics-> Budget:MainTopic -marker-> urgent:Marker
 *                -markers-> important:Marker                       Quebec -crossRef-> Montreal (seule arête non containment)
 *   8 nœuds ; références : centralTopic 1..1, markers 0..*, mainTopics 0..*, subTopics 0..*, subsubTopics 0..*, crossRef 0..1, marker 0..5
 *   (Topic est la super-classe de CentralTopic, MainTopic, SubTopic.)
 *
 * Les comptes dans les vérifications sont ceux de cet état de départ, voir chaque cas.
 */
object LabCases {
    private val APPLY = Answer(Choice.APPLY)
    private val REJECT = Answer(Choice.REJECT)
    private val CREATE = Answer(Choice.CREATE_TARGETS)
    private val LINK = Answer(Choice.LINK_TO_EXISTING)

    val all: List<LabCase> = renames() + deletes() + creates() + bounds() + targets() + containments() + opposites() + classes() + combinations() +
        attributes() + atomic() + safety()

    // ------------------------------------------------------------------ renommer
    private fun renames() = listOf(
        LabCase("Rename", "Rename a reference (SubTopic.crossRef -> related)",
            "the crossRef link Quebec -> Montreal is now called related",
            change = { set("SubTopic.crossRef", "name", "related") }) {
            expect("done", 1, done); expect("rejected", 0, rejected)
            expect("crossRef links", 0, edges("crossRef")); expect("related links", 1, edges("related"))
            expectTrue("Quebec -related-> Montreal", edge("Quebec", "related", "Montreal"))
        },
        LabCase("Rename", "Rename a containment reference (CentralTopic.mainTopics -> branches)",
            "the 2 links stay containment links (renamed in Cypher)",
            change = { set("CentralTopic.mainTopics", "name", "branches") }) {
            expect("mainTopics links", 0, edges("mainTopics")); expect("branches links", 2, edges("branches"))
            expect("branches containment links", 2, containmentEdges("branches", true))
        },
        LabCase("Rename", "Rename an inherited reference (Topic.marker -> tag)",
            "the link Budget -> urgent is renamed (Budget is a MainTopic, a subclass of Topic)",
            change = { set("Topic.marker", "name", "tag") }) {
            expect("marker links", 0, edges("marker")); expect("tag links", 1, edges("tag"))
            expect("tag containment links", 1, containmentEdges("tag", true))
        },
        LabCase("Rename", "Rename a reference that has no link (SubTopic.subsubTopics -> children)",
            "nothing to move in the model",
            change = { set("SubTopic.subsubTopics", "name", "children") }) {
            expect("done", 1, done); expect("questions", 0, asked.size)
        },
        LabCase("Rename", "Rename to a name already used by links (crossRef -> related, a stray 'related' link exists)",
            "rejected: the two kinds of links would be mixed",
            prepare = { link("Montreal", "related", "Quebec") },
            change = { set("SubTopic.crossRef", "name", "related") }) {
            expect("rejected", 1, rejected); expect("done", 0, done)
            expect("crossRef links", 1, edges("crossRef")); expect("related links", 1, edges("related"))
        },
        LabCase("Rename", "Rename a reference that has a link from a node to itself (Person.friend -> pal, Alice -> Alice)",
            "the loop is renamed too",
            prepare = { newClass("Person"); newRef("Person", "friend", "Person"); node("Alice", "Person"); link("Alice", "friend", "Alice") },
            change = { set("Person.friend", "name", "pal") }) {
            expect("friend links", 0, edges("friend")); expect("pal links", 1, edges("pal")); expectTrue("Alice -pal-> Alice", edge("Alice", "pal", "Alice"))
        },
        LabCase("Rename", "Swap the names of two references (crossRef <-> subsubTopics)",
            "rejected: known danger, the links of both references would be mixed",
            change = { set("SubTopic.crossRef", "name", "subsubTopics"); set("SubTopic.subsubTopics", "name", "crossRef") }) {
            expect("done", 0, done); expect("rejected", 2, rejected)
            expect("crossRef links", 1, edges("crossRef")); expect("containment crossRef", 0, containmentEdges("crossRef", true))
        },
        LabCase("Rename", "Rename a class and one of its references (MainTopic -> Branch, subTopics -> children)",
            "labels and link types follow",
            change = { set("MainTopic", "name", "Branch"); set("MainTopic.subTopics", "name", "children") }) {
            expect("Branch nodes", 2, nodes("Branch")); expect("MainTopic nodes", 0, nodes("MainTopic"))
            expect("children links", 2, edges("children")); expect("subTopics links", 0, edges("subTopics"))
            expect("done", 2, done)
        },
        LabCase("Rename", "Rename the target class of a reference (SubTopic -> Leaf)",
            "only the labels change; crossRef is untouched",
            change = { set("SubTopic", "name", "Leaf") }) {
            expect("Leaf nodes", 2, nodes("Leaf")); expect("crossRef links", 1, edges("crossRef")); expect("done", 1, done)
        }
    )

    // ------------------------------------------------------------------ supprimer
    private fun deletes() = listOf(
        LabCase("Delete", "Delete a reference (SubTopic.crossRef), answer APPLY",
            "the link disappears, both SubTopics stay",
            answers = listOf(APPLY), change = { deleteRef("SubTopic.crossRef") }) {
            expect("crossRef links", 0, edges("crossRef")); expect("SubTopic nodes", 2, nodes("SubTopic")); expect("questions", 1, asked.size)
        },
        LabCase("Delete", "Delete a reference (SubTopic.crossRef), answer REJECT",
            "nothing changes in the model",
            answers = listOf(REJECT), change = { deleteRef("SubTopic.crossRef") }) {
            expect("crossRef links", 1, edges("crossRef")); expect("rejected", 1, rejected)
        },
        LabCase("Delete", "Delete a reference that has a link from a node to itself (Person.friend, Alice -> Alice), APPLY",
            "the loop is removed, Alice stays",
            answers = listOf(APPLY),
            prepare = { newClass("Person"); newRef("Person", "friend", "Person"); node("Alice", "Person"); link("Alice", "friend", "Alice") },
            change = { deleteRef("Person.friend") }) {
            expect("friend links", 0, edges("friend")); expect("Person nodes", 1, nodes("Person"))
        },
        LabCase("Delete", "Delete a reference that has no link (SubTopic.subsubTopics)",
            "no question",
            change = { deleteRef("SubTopic.subsubTopics") }) {
            expect("questions", 0, asked.size); expect("done", 1, done)
        },
        LabCase("Delete", "Delete a containment reference (CentralTopic.mainTopics), answer APPLY",
            "5 nodes are deleted: 2 MainTopics, 2 SubTopics, the marker 'urgent'",
            answers = listOf(APPLY), change = { deleteRef("CentralTopic.mainTopics") }) {
            expectTrue("the question announces 5 nodes: ${asked.firstOrNull()?.reason}", asked.firstOrNull()?.reason?.contains("5 node") == true)
            expect("MainTopic nodes", 0, nodes("MainTopic")); expect("SubTopic nodes", 0, nodes("SubTopic"))
            expect("Marker nodes", 1, nodes("Marker")); expect("CentralTopic nodes", 1, nodes("CentralTopic"))
        },
        LabCase("Delete", "Delete a containment reference (CentralTopic.mainTopics), answer REJECT",
            "all 8 nodes stay",
            answers = listOf(REJECT), change = { deleteRef("CentralTopic.mainTopics") }) {
            expect("MainTopic nodes", 2, nodes("MainTopic")); expect("SubTopic nodes", 2, nodes("SubTopic")); expect("Marker nodes", 2, nodes("Marker"))
        },
        LabCase("Delete", "Delete an inherited containment reference (Topic.marker)",
            "the marker 'urgent' (1 node) is deleted after the question",
            answers = listOf(APPLY), change = { deleteRef("Topic.marker") }) {
            expect("Marker nodes", 1, nodes("Marker")); expect("questions", 1, asked.size)
        },
        LabCase("Delete", "Delete a containment reference whose nodes are needed elsewhere",
            "rejected: CentralTopic.focus (1..1) would lose its target Quebec",
            prepare = { newRef("CentralTopic", "focus", "SubTopic", false, 1, 1); link("Central", "focus", "Quebec") },
            change = { deleteRef("MainTopic.subTopics") }) {
            expect("rejected", 1, rejected); expect("questions", 0, asked.size); expect("SubTopic nodes", 2, nodes("SubTopic"))
            expect("focus links", 1, edges("focus"))
        },
        LabCase("Delete", "Delete a reference that has an opposite (crossRef, opposite referencedBy)",
            "crossRef links go; the referencedBy links stay (and the opposite is removed from the metamodel)",
            answers = listOf(APPLY),
            prepare = { newRef("SubTopic", "referencedBy"  , "SubTopic"); pair("SubTopic.crossRef", "SubTopic.referencedBy"); link("Montreal", "referencedBy", "Quebec") },
            change = { deleteRef("SubTopic.crossRef") }) {
            expect("crossRef links", 0, edges("crossRef")); expect("referencedBy links", 1, edges("referencedBy")); expect("done", 2, done)
        }
    )

    // ------------------------------------------------------------------ créer
    private fun creates() = listOf(
        LabCase("Create", "Create an optional reference (Topic.links -> Topic 0..*)",
            "nothing to do",
            change = { newRef("Topic", "links", "Topic") }) {
            expect("done", 1, done); expect("questions", 0, asked.size); expect("links", 0, edges("links"))
        },
        LabCase("Create", "Create a mandatory reference on a class without instance (new Person.friend 1..*)",
            "no instance: nothing to fill",
            change = { newClass("Person"); newRef("Person", "friend", "Person", false, 1, -1) }) {
            expect("done", 2, done); expect("questions", 0, asked.size)
        },
        LabCase("Create", "Create a mandatory reference MindMap.owner -> Person [1..1], CREATE_TARGETS",
            "the question offers [CREATE_TARGETS, REJECT] (no Person exists); a Person with a default name is created",
            answers = listOf(CREATE),
            change = { newClass("Person"); newAttr("Person", "name", "EString", 1); newRef("MindMap", "owner", "Person", false, 1, 1) }) {
            expectOptions(0, Choice.CREATE_TARGETS, Choice.REJECT)
            expect("Person nodes", 1, nodes("Person")); expect("owner links", 1, edges("owner")); expect("Person with a name", 1, nodesWith("Person", "name"))
        },
        LabCase("Create", "Create a mandatory reference MindMap.owner -> Person [1..1], LINK_TO_EXISTING",
            "the existing Person Alice is linked, no Person is created",
            answers = listOf(LINK),
            prepare = { newClass("Person"); newAttr("Person", "name", "EString", 1); node("Alice", "Person", "name" to "Alice") },
            change = { newRef("MindMap", "owner", "Person", false, 1, 1) }) {
            expectOptions(0, Choice.CREATE_TARGETS, Choice.LINK_TO_EXISTING, Choice.REJECT)
            expect("Person nodes", 1, nodes("Person")); expectTrue("Trip -owner-> Alice", edge("Trip", "owner", "Alice"))
        },
        LabCase("Create", "Create a mandatory reference MindMap.owner -> Person [1..1], answer REJECT",
            "no link is created",
            answers = listOf(REJECT),
            prepare = { newClass("Person"); node("Alice", "Person") },
            change = { newRef("MindMap", "owner", "Person", false, 1, 1) }) {
            expect("owner links", 0, edges("owner")); expect("rejected", 1, rejected)
        },
        LabCase("Create", "Create a mandatory CONTAINMENT reference Marker.note -> Note [1..1]",
            "only [CREATE_TARGETS, REJECT] (a contained node has one container): 2 Notes are created as children",
            answers = listOf(CREATE),
            change = { newClass("Note"); newRef("Marker", "note", "Note", true, 1, 1) }) {
            expectOptions(0, Choice.CREATE_TARGETS, Choice.REJECT)
            expect("Note nodes", 2, nodes("Note")); expect("note containment links", 2, containmentEdges("note", true))
        },
        LabCase("Create", "Create a reference with lowerBound 2 (MindMap.owners -> Person [2..*])",
            "2 Persons are created for the MindMap",
            answers = listOf(CREATE),
            change = { newClass("Person"); newRef("MindMap", "owners", "Person", false, 2, -1) }) {
            expect("Person nodes", 2, nodes("Person")); expect("owners links", 2, edges("owners"))
        },
        LabCase("Create", "Create a self-mandatory reference (Topic.parent -> Topic [1..1])",
            "CREATE_TARGETS is not offered (a created Topic would need a parent itself); all 5 topics are linked to an existing one",
            answers = listOf(LINK),
            change = { newRef("Topic", "parent", "Topic", false, 1, 1) }) {
            expectOptions(0, Choice.LINK_TO_EXISTING, Choice.REJECT)
            expect("parent links", 5, edges("parent")); expect("nodes", 8, nodes("CentralTopic") + nodes("MainTopic") + nodes("SubTopic") + nodes("MindMap") + nodes("Marker"))
        },
        LabCase("Create", "Create a mandatory reference that cannot be filled (target needs its own mandatory reference, no instance)",
            "rejected: nothing to link, nothing that can be created",
            change = { newClass("Person"); newRef("Person", "boss", "Person", false, 1, 1); newRef("MindMap", "owner", "Person", false, 1, 1) }) {
            expect("rejected", 1, rejected); expect("done", 2, done); expect("questions", 0, asked.size); expect("Person nodes", 0, nodes("Person"))
        },
        LabCase("Create", "Create two optional opposite references (MindMap.owner <-> Person.maps)",
            "nothing to do",
            change = {
                newClass("Person"); newRef("Person", "maps", "MindMap", false, 0, -1); newRef("MindMap", "owner", "Person", false, 0, 1)
                pair("MindMap.owner", "Person.maps")
            }) {
            expect("done", 3, done); expect("rejected", 0, rejected); expect("questions", 0, asked.size)
        },
        LabCase("Create", "Create a mandatory reference with an opposite (MindMap.owner [1..1] <-> Person.maps), CREATE_TARGETS",
            "the new Person gets the mirror link maps -> MindMap",
            answers = listOf(CREATE),
            change = {
                newClass("Person"); newRef("Person", "maps", "MindMap", false, 0, -1); newRef("MindMap", "owner", "Person", false, 1, 1)
                pair("MindMap.owner", "Person.maps")
            }) {
            expect("Person nodes", 1, nodes("Person")); expect("owner links", 1, edges("owner")); expect("maps links", 1, edges("maps"))
            expectTrue("Trip -owner-> a Person", edges("owner") == 1L)
        },
        LabCase("Create", "Create a reference whose opposite already has links (new cites <-> existing referencedBy)",
            "the existing link gets its mirror: Montreal -cites-> Quebec",
            prepare = { newRef("SubTopic", "referencedBy", "SubTopic"); link("Quebec", "referencedBy", "Montreal") },
            change = { newRef("SubTopic", "cites", "SubTopic"); pair("SubTopic.cites", "SubTopic.referencedBy") }) {
            expect("done", 2, done); expect("cites links", 1, edges("cites")); expectTrue("Montreal -cites-> Quebec", edge("Montreal", "cites", "Quebec"))
        },
        LabCase("Create", "Create a mandatory reference whose opposite is a containment (MindMap.owner [1..1] <-> Person.maps, Person contains MindMap)",
            "REJECTED (both references of the pair): the mirror link would have to be a containment link",
            prepare = { newClass("Person"); node("Alice", "Person") },
            change = {
                newRef("Person", "maps", "MindMap", true, 0, -1); newRef("MindMap", "owner", "Person", false, 1, 1)
                pair("MindMap.owner", "Person.maps")
            }) {
            expect("rejected", 2, rejected); expect("questions", 0, asked.size); expect("owner links", 0, edges("owner"))
            expectTrue("metamodel unchanged", metamodelUntouched)
        },
        LabCase("Create", "Create an optional containment reference (MainTopic.notes -> Marker)",
            "nothing to do",
            change = { newRef("MainTopic", "notes", "Marker", true, 0, -1) }) {
            expect("done", 1, done); expect("questions", 0, asked.size)
        }
    )

    // ------------------------------------------------------------------ bornes
    private fun bounds() = listOf(
        LabCase("Bounds", "Relax an upper bound (Topic.marker 0..5 -> 0..*)",
            "nothing to do",
            change = { set("Topic.marker", "upperBound", -1) }) { expect("done", 1, done); expect("questions", 0, asked.size) },
        LabCase("Bounds", "Tighten an upper bound that holds (Topic.marker 0..5 -> 0..1)",
            "accepted: no Topic has more than 1 marker",
            change = { set("Topic.marker", "upperBound", 1) }) { expect("done", 1, done); expect("rejected", 0, rejected) },
        LabCase("Bounds", "Tighten an upper bound that is violated (Topic.marker 0..5 -> 0..1, Budget has 2 markers)",
            "REJECTED: breaking change, the integrity cannot be kept",
            prepare = { child("Budget", "marker", "urgent2", "Marker", "name" to "urgent2") },
            change = { set("Topic.marker", "upperBound", 1) }) {
            expect("rejected", 1, rejected); expect("marker links", 2, edges("marker"))
            expectTrue("the reason says breaking change", report.any { it.contains("breaking change") })
        },
        LabCase("Bounds", "MindMap.centralTopic 1..* -> 1..1 with two central topics",
            "REJECTED: the model cannot satisfy 1..1 (the user's example)",
            prepare = { set("MindMap.centralTopic", "upperBound", -1); child("Trip", "centralTopic", "Central2", "CentralTopic", "name" to "Second") },
            change = { set("MindMap.centralTopic", "upperBound", 1) }) {
            expect("rejected", 1, rejected); expect("CentralTopic nodes", 2, nodes("CentralTopic"))
        },
        LabCase("Bounds", "MindMap.centralTopic 1..* -> 1..1 with one central topic",
            "accepted: the model already satisfies 1..1",
            prepare = { set("MindMap.centralTopic", "upperBound", -1) },
            change = { set("MindMap.centralTopic", "upperBound", 1) }) { expect("done", 1, done); expect("rejected", 0, rejected) },
        LabCase("Bounds", "Relax a lower bound (MindMap.centralTopic 1..1 -> 0..1)",
            "nothing to do",
            change = { set("MindMap.centralTopic", "lowerBound", 0) }) { expect("done", 1, done); expect("questions", 0, asked.size) },
        LabCase("Bounds", "Raise a lower bound that holds (CentralTopic.mainTopics 0..* -> 1..*)",
            "accepted: the central topic has 2 main topics",
            change = { set("CentralTopic.mainTopics", "lowerBound", 1) }) { expect("done", 1, done); expect("questions", 0, asked.size) },
        LabCase("Bounds", "Raise a lower bound that is violated, containment (MainTopic.subTopics -> 1..*), CREATE_TARGETS",
            "Budget has no subtopic: only [CREATE_TARGETS, REJECT]; a SubTopic is created under Budget",
            answers = listOf(CREATE), change = { set("MainTopic.subTopics", "lowerBound", 1) }) {
            expectOptions(0, Choice.CREATE_TARGETS, Choice.REJECT)
            expect("SubTopic nodes", 3, nodes("SubTopic")); expect("subTopics links", 3, edges("subTopics"))
        },
        LabCase("Bounds", "Raise a lower bound that is violated (SubTopic.crossRef 0..1 -> 1..1), LINK_TO_EXISTING",
            "Montreal has no crossRef: it is linked to an existing SubTopic",
            answers = listOf(LINK), change = { set("SubTopic.crossRef", "lowerBound", 1) }) {
            expectOptions(0, Choice.LINK_TO_EXISTING, Choice.REJECT) // un nouveau SubTopic devrait lui-même avoir un crossRef
            expect("crossRef links", 2, edges("crossRef")); expect("SubTopic nodes", 2, nodes("SubTopic"))
        },
        LabCase("Bounds", "Raise a lower bound where a new target would need one too (SubTopic.crossRef -> 1..1)",
            "CREATE_TARGETS is not offered (the new SubTopic would need a crossRef itself); REJECT: nothing changes",
            answers = listOf(REJECT), change = { set("SubTopic.crossRef", "lowerBound", 1) }) {
            expectOptions(0, Choice.LINK_TO_EXISTING, Choice.REJECT); expectTrue("metamodel unchanged", metamodelUntouched)
        },
        LabCase("Bounds", "Raise a lower bound that is violated (SubTopic.crossRef -> 1..1), answer REJECT",
            "nothing changes in the model",
            answers = listOf(REJECT), change = { set("SubTopic.crossRef", "lowerBound", 1) }) {
            expect("crossRef links", 1, edges("crossRef")); expect("rejected", 1, rejected)
        }
    )

    // ------------------------------------------------------------------ cible
    private fun targets() = listOf(
        LabCase("Target", "Widen the target (crossRef: SubTopic -> Topic)",
            "accepted: the existing link is still valid",
            change = { retarget("SubTopic.crossRef", "Topic") }) {
            expect("done", 1, done); expect("questions", 0, asked.size); expect("crossRef links", 1, edges("crossRef"))
        },
        LabCase("Target", "Narrow the target while the links stay valid (crossRef: Topic -> SubTopic)",
            "accepted: Montreal is a SubTopic",
            prepare = { retarget("SubTopic.crossRef", "Topic") },
            change = { retarget("SubTopic.crossRef", "SubTopic") }) {
            expect("done", 1, done); expect("questions", 0, asked.size); expect("crossRef links", 1, edges("crossRef"))
        },
        LabCase("Target", "Change the target so that a link becomes invalid (crossRef -> CentralTopic), APPLY",
            "the link Quebec -> Montreal is removed, both nodes stay",
            answers = listOf(APPLY), change = { retarget("SubTopic.crossRef", "CentralTopic") }) {
            expect("crossRef links", 0, edges("crossRef")); expect("SubTopic nodes", 2, nodes("SubTopic"))
        },
        LabCase("Target", "Change the target so that a link becomes invalid (crossRef -> CentralTopic), REJECT",
            "nothing changes in the model",
            answers = listOf(REJECT), change = { retarget("SubTopic.crossRef", "CentralTopic") }) { expect("crossRef links", 1, edges("crossRef")) },
        LabCase("Target", "Change the target when removing the links breaks a lower bound",
            "REJECTED: Montreal and Quebec would have no crossRef (1..1)",
            prepare = { set("SubTopic.crossRef", "lowerBound", 1); link("Montreal", "crossRef", "Quebec") },
            change = { retarget("SubTopic.crossRef", "CentralTopic") }) {
            expect("rejected", 1, rejected); expect("questions", 0, asked.size); expect("crossRef links", 2, edges("crossRef"))
        },
        LabCase("Target", "Change the target of a containment reference (MainTopic.subTopics -> Marker), APPLY",
            "the 2 SubTopics are deleted with the links",
            answers = listOf(APPLY), change = { retarget("MainTopic.subTopics", "Marker") }) {
            expectTrue("the question announces 2 nodes: ${asked.firstOrNull()?.reason}", asked.firstOrNull()?.reason?.contains("2 node") == true)
            expect("SubTopic nodes", 0, nodes("SubTopic")); expect("subTopics links", 0, edges("subTopics")); expect("Marker nodes", 2, nodes("Marker"))
        },
        LabCase("Target", "Change the target of a reference that has an opposite",
            "REJECTED: not supported (also an invalid metamodel: the opposite is not on the new target)",
            prepare = { newRef("SubTopic", "referencedBy", "SubTopic"); pair("SubTopic.crossRef", "SubTopic.referencedBy") },
            change = { retarget("SubTopic.crossRef", "Topic") }) {
            expectTrue("at least one rejection", rejected >= 1); expect("done", 0, done); expect("crossRef links", 1, edges("crossRef"))
        }
    )

    // ------------------------------------------------------------------ containment
    private fun containments() = listOf(
        LabCase("Containment", "Make a reference containment when each target has no other container (Topic.author -> Person)",
            "accepted: the link becomes a containment link",
            prepare = { newClass("Person"); newRef("Topic", "author", "Person", false, 0, 1); node("Alice", "Person"); link("Central", "author", "Alice") },
            change = { set("Topic.author", "containment", true) }) {
            expect("done", 1, done); expect("author containment links", 1, containmentEdges("author", true))
        },
        LabCase("Containment", "Make a reference containment when a target has two containers (crossRef)",
            "REJECTED: Montreal already has a container (Destinations)",
            change = { set("SubTopic.crossRef", "containment", true) }) {
            expect("rejected", 1, rejected); expect("crossRef containment links", 0, containmentEdges("crossRef", true))
        },
        LabCase("Containment", "Make a reference containment when a node would contain itself (Person.friend, Alice -> Alice)",
            "REJECTED: cycle",
            prepare = { newClass("Person"); newRef("Person", "friend", "Person", false, 0, -1); node("Alice", "Person"); link("Alice", "friend", "Alice") },
            change = { set("Person.friend", "containment", true) }) {
            expect("rejected", 1, rejected); expect("friend containment links", 0, containmentEdges("friend", true))
        },
        LabCase("Containment", "Make a reference containment when two nodes would contain each other (Person.friend, Alice <-> Bob)",
            "REJECTED: cycle through links that are not containment yet",
            prepare = {
                newClass("Person"); newRef("Person", "friend", "Person", false, 0, -1); node("Alice", "Person"); node("Bob", "Person")
                link("Alice", "friend", "Bob"); link("Bob", "friend", "Alice")
            },
            change = { set("Person.friend", "containment", true) }) {
            expect("rejected", 1, rejected); expect("friend containment links", 0, containmentEdges("friend", true))
        },
        LabCase("Containment", "Make a reference non containment (SubTopic.subsubTopics, 1 link)",
            "accepted: the link stays, no longer a containment link",
            prepare = { child("Montreal", "subsubTopics", "OldPort", "SubTopic", "name" to "Old Port") },
            change = { set("SubTopic.subsubTopics", "containment", false) }) {
            expect("done", 1, done); expect("subsubTopics links", 1, edges("subsubTopics")); expect("containment links", 0, containmentEdges("subsubTopics", true))
        },
        LabCase("Containment", "Make a reference containment when it has no link",
            "accepted",
            prepare = { newRef("Topic", "links", "Topic") },
            change = { set("Topic.links", "containment", true) }) { expect("done", 1, done); expect("rejected", 0, rejected) }
    )

    // ------------------------------------------------------------------ opposée
    private fun opposites() = listOf(
        LabCase("Opposite", "Add an opposite (crossRef <-> referencedBy), one link without its mirror",
            "the mirror Montreal -referencedBy-> Quebec is created",
            prepare = { newRef("SubTopic", "referencedBy", "SubTopic") },
            change = { pair("SubTopic.crossRef", "SubTopic.referencedBy") }) {
            expect("done", 2, done); expect("referencedBy links", 1, edges("referencedBy")); expectTrue("Montreal -referencedBy-> Quebec", edge("Montreal", "referencedBy", "Quebec"))
        },
        LabCase("Opposite", "Add an opposite when the mirror already exists",
            "nothing is created",
            prepare = { newRef("SubTopic", "referencedBy", "SubTopic"); link("Montreal", "referencedBy", "Quebec") },
            change = { pair("SubTopic.crossRef", "SubTopic.referencedBy") }) {
            expect("done", 2, done); expect("referencedBy links", 1, edges("referencedBy")); expect("crossRef links", 1, edges("crossRef"))
        },
        LabCase("Opposite", "Add an opposite whose mirror would break an upper bound (crossRef 0..1)",
            "REJECTED: Montreal would get 2 crossRef links",
            prepare = {
                newRef("SubTopic", "referencedBy", "SubTopic"); child("Budget", "subTopics", "Food", "SubTopic", "name" to "Food")
                link("Quebec", "referencedBy", "Montreal"); link("Food", "referencedBy", "Montreal")
            },
            change = { pair("SubTopic.crossRef", "SubTopic.referencedBy") }) {
            expect("rejected", 2, rejected); expect("done", 0, done); expect("crossRef links", 1, edges("crossRef")); expect("referencedBy links", 2, edges("referencedBy"))
        },
        LabCase("Opposite", "Remove an opposite",
            "the links of both references stay",
            prepare = { newRef("SubTopic", "referencedBy", "SubTopic"); pair("SubTopic.crossRef", "SubTopic.referencedBy"); link("Montreal", "referencedBy", "Quebec") },
            change = { unpair("SubTopic.crossRef", "SubTopic.referencedBy") }) {
            expect("done", 2, done); expect("crossRef links", 1, edges("crossRef")); expect("referencedBy links", 1, edges("referencedBy"))
        },
        LabCase("Opposite", "Change the opposite of crossRef (referencedBy -> seenBy)",
            "the new opposite gets its mirror link, the old one keeps its links",
            prepare = { newRef("SubTopic", "referencedBy", "SubTopic"); newRef("SubTopic", "seenBy", "SubTopic")
                pair("SubTopic.crossRef", "SubTopic.referencedBy"); link("Montreal", "referencedBy", "Quebec") },
            change = { unpair("SubTopic.crossRef", "SubTopic.referencedBy"); pair("SubTopic.crossRef", "SubTopic.seenBy") }) {
            expect("done", 3, done); expect("seenBy links", 1, edges("seenBy")); expect("referencedBy links", 1, edges("referencedBy"))
        },
        LabCase("Opposite", "Rename a reference that has an opposite (crossRef -> related)",
            "only the crossRef links are renamed",
            prepare = { newRef("SubTopic", "referencedBy", "SubTopic"); pair("SubTopic.crossRef", "SubTopic.referencedBy"); link("Montreal", "referencedBy", "Quebec") },
            change = { set("SubTopic.crossRef", "name", "related") }) {
            expect("related links", 1, edges("related")); expect("crossRef links", 0, edges("crossRef")); expect("referencedBy links", 1, edges("referencedBy"))
        },
        LabCase("Opposite", "Opposite of a containment reference (MainTopic.subTopics <-> SubTopic.parentTopic)",
            "the mirror links parentTopic are created (non containment) for the 2 SubTopics",
            change = { newRef("SubTopic", "parentTopic", "MainTopic", false, 0, 1); pair("MainTopic.subTopics", "SubTopic.parentTopic") }) {
            expect("done", 2, done); expect("parentTopic links", 2, edges("parentTopic")); expect("parentTopic containment links", 0, containmentEdges("parentTopic", true))
        },
        LabCase("Opposite", "Opposite whose mirror links would have to be containment (crossRef <-> contained)",
            "REJECTED: creating containment mirror links is not supported",
            change = { newRef("SubTopic", "contained", "SubTopic", true, 0, 1); pair("SubTopic.crossRef", "SubTopic.contained") }) {
            expect("rejected", 2, rejected); expect("contained links", 0, edges("contained"))
        }
    )

    // ------------------------------------------------------------------ classes
    private fun personWithAuthor(): Lab.() -> Unit = {
        newClass("Person"); newRef("Topic", "author", "Person", false, 0, 1); node("Alice", "Person"); link("Central", "author", "Alice")
    }

    private fun classes() = listOf(
        LabCase("Classes", "Delete a class that has no instance",
            "nothing to do",
            prepare = { newClass("Note") }, change = { deleteClass("Note") }) { expect("done", 1, done); expect("questions", 0, asked.size) },
        LabCase("Classes", "Delete a class (Person) and the reference to it (Topic.author), APPLY twice",
            "the link, then the Person, are deleted",
            answers = listOf(APPLY, APPLY),
            prepare = personWithAuthor(), change = { deleteRef("Topic.author"); deleteClass("Person") }) {
            expect("Person nodes", 0, nodes("Person")); expect("author links", 0, edges("author")); expect("questions", 2, asked.size)
        },
        LabCase("Classes", "Delete a class that has instances, answer REJECT for the class",
            "the Person stays",
            answers = listOf(APPLY, REJECT),
            prepare = personWithAuthor(), change = { deleteRef("Topic.author"); deleteClass("Person") }) {
            expect("Person nodes", 1, nodes("Person")); expect("author links", 0, edges("author"))
        },
        LabCase("Classes", "Delete a class whose instances contain other nodes",
            "the question announces 3 nodes (Alice and her 2 Notes)",
            answers = listOf(APPLY, APPLY),
            prepare = {
                newClass("Note"); newClass("Person"); newRef("Person", "notes", "Note", true, 0, -1); newRef("Topic", "author", "Person", false, 0, 1)
                node("Alice", "Person"); child("Alice", "notes", "n1", "Note"); child("Alice", "notes", "n2", "Note"); link("Central", "author", "Alice")
            },
            change = { deleteRef("Topic.author"); deleteClass("Person") }) {
            expectTrue("the question announces 3 nodes: ${asked.getOrNull(1)?.reason}", asked.getOrNull(1)?.reason?.contains("3 node") == true)
            expect("Person nodes", 0, nodes("Person")); expect("Note nodes", 0, nodes("Note"))
        },
        LabCase("Classes", "Delete a class whose contained nodes are needed elsewhere (Topic.favorite 1..* -> Note)",
            "REJECTED: the 5 topics would lose their favorite Note",
            answers = listOf(APPLY),
            prepare = {
                newClass("Note"); newClass("Person"); newRef("Person", "notes", "Note", true, 0, -1); newRef("Topic", "author", "Person", false, 0, 1)
                newRef("Topic", "favorite", "Note", false, 1, -1)
                node("Alice", "Person"); child("Alice", "notes", "n1", "Note"); link("Central", "author", "Alice")
                listOf("Central", "Destinations", "Budget", "Quebec", "Montreal").forEach { link(it, "favorite", "n1") }
            },
            change = { deleteRef("Topic.author"); deleteClass("Person") }) {
            expect("rejected", 1, rejected); expect("Person nodes", 1, nodes("Person")); expect("Note nodes", 1, nodes("Note")); expect("favorite links", 5, edges("favorite"))
        },
        LabCase("Classes", "Delete a class but keep the references that point to it (Marker)",
            "REJECTED: two references would have no target. The class stays in the metamodel AND the model",
            change = { deleteClass("Marker") }) {
            expect("rejected", 1, rejected); expect("done", 0, done); expect("questions", 0, asked.size)
            expect("Marker nodes", 2, nodes("Marker")); expectTrue("class Marker still in the metamodel", hasClass("Marker"))
        },
        LabCase("Classes", "Delete a super-class while its subclasses stay (Topic)",
            "REJECTED: the subclasses lose their super-class; Topic itself has no instance",
            change = { deleteClass("Topic") }) {
            expectTrue("at least 3 rejections", rejected >= 3); expect("questions", 0, asked.size); expect("SubTopic nodes", 2, nodes("SubTopic"))
            expectTrue("metamodel unchanged", metamodelUntouched)
        },
        LabCase("Classes", "Delete a class and both references to it (Marker, markers, marker)",
            "the Markers are deleted with the containment references: 2 questions, then the class has no instance",
            answers = listOf(APPLY, APPLY),
            change = { deleteRef("MindMap.markers"); deleteRef("Topic.marker"); deleteClass("Marker") }) {
            expect("Marker nodes", 0, nodes("Marker")); expect("done", 3, done); expect("questions", 2, asked.size)
        }
    )

    // ------------------------------------------------------------------ plusieurs modifications en même temps
    private fun combinations() = listOf(
        LabCase("Combinations", "Rename a class, rename a reference, delete an unused reference",
            "3 steps, no question",
            change = { set("MainTopic", "name", "Branch"); set("SubTopic.crossRef", "name", "related"); deleteRef("SubTopic.subsubTopics") }) {
            expect("done", 3, done); expect("Branch nodes", 2, nodes("Branch")); expect("related links", 1, edges("related")); expect("questions", 0, asked.size)
        },
        LabCase("Combinations", "New class + mandatory attribute + mandatory reference + attribute rename",
            "Topic.name -> label (5 topics), a Person with a default name is created for the MindMap",
            answers = listOf(CREATE),
            change = {
                set("Topic.name", "name", "label")
                newClass("Person"); newAttr("Person", "name", "EString", 1); newRef("MindMap", "owner", "Person", false, 1, 1)
            }) {
            expect("done", 4, done); expect("Person nodes", 1, nodes("Person")); expect("Person with a name", 1, nodesWith("Person", "name"))
            expect("Topics with a label", 5, nodesWith("CentralTopic", "label") + nodesWith("MainTopic", "label") + nodesWith("SubTopic", "label"))
        },
        LabCase("Combinations", "Several references of the same class changed together (MindMap)",
            "markers renamed, centralTopic relaxed, owner (mandatory) and reviewers created",
            answers = listOf(CREATE),
            change = {
                set("MindMap.markers", "name", "tags"); set("MindMap.centralTopic", "lowerBound", 0)
                newClass("Person"); newRef("MindMap", "owner", "Person", false, 1, 1); newRef("MindMap", "reviewers", "Person")
            }) {
            expect("done", 5, done); expect("tags links", 1, edges("tags")); expect("owner links", 1, edges("owner")); expect("Person nodes", 1, nodes("Person"))
        },
        LabCase("Combinations", "All the properties of one reference at once (crossRef: rename, widen, upper 1 -> 3, lower 0 -> 1)",
            "4 steps in the order rename, target, upper, lower; one question (link the nodes that lack a crossRef)",
            answers = listOf(LINK),
            change = { set("SubTopic.crossRef", "name", "related"); retarget("SubTopic.crossRef", "Topic"); set("SubTopic.crossRef", "upperBound", 3); set("SubTopic.crossRef", "lowerBound", 1) }) {
            expect("done", 4, done); expect("related links", 2, edges("related")); expect("crossRef links", 0, edges("crossRef")); expect("questions", 1, asked.size)
        },
        LabCase("Combinations", "Delete a containment reference, create a class and a mandatory reference",
            "2 questions: delete 5 nodes (APPLY), create the owner (CREATE_TARGETS)",
            answers = listOf(APPLY, CREATE),
            change = { deleteRef("CentralTopic.mainTopics"); newClass("Person"); newRef("MindMap", "owner", "Person", false, 1, 1) }) {
            expect("MainTopic nodes", 0, nodes("MainTopic")); expect("Person nodes", 1, nodes("Person")); expect("owner links", 1, edges("owner"))
        },
        LabCase("Combinations", "Tighten the upper bound and raise the lower bound of one containment reference (subTopics 0..* -> 1..2)",
            "Destinations has 2 subtopics (fine), Budget has none: a SubTopic is created",
            answers = listOf(CREATE),
            change = { set("MainTopic.subTopics", "upperBound", 2); set("MainTopic.subTopics", "lowerBound", 1) }) {
            expect("done", 2, done); expect("SubTopic nodes", 3, nodes("SubTopic"))
        },
        LabCase("Combinations", "Two safe bound changes on two references",
            "Topic.marker -> 0..1 and MindMap.markers -> 0..1 both hold",
            change = { set("Topic.marker", "upperBound", 1); set("MindMap.markers", "upperBound", 1) }) { expect("done", 2, done); expect("rejected", 0, rejected) },
        LabCase("Combinations", "One safe, one rejected, one question, one rename",
            "marker 0..5 -> 0..1 REJECTED (Budget has 2), crossRef deleted (APPLY), mainTopics renamed",
            answers = listOf(APPLY),
            prepare = { child("Budget", "marker", "urgent2", "Marker", "name" to "urgent2") },
            change = { set("Topic.marker", "upperBound", 1); deleteRef("SubTopic.crossRef"); set("CentralTopic.mainTopics", "name", "branches") }) {
            expect("done", 2, done); expect("rejected", 1, rejected); expect("questions", 1, asked.size)
            expect("crossRef links", 0, edges("crossRef")); expect("branches links", 2, edges("branches")); expect("marker links", 2, edges("marker"))
        },
        LabCase("Combinations", "Everything at once",
            "rename a class and a reference, delete crossRef, new Person.author [1..1] on all topics, markers 0..* -> 2..*, subsubTopics non containment",
            answers = listOf(APPLY, CREATE, CREATE),
            change = {
                set("MainTopic", "name", "Branch"); set("MainTopic.subTopics", "name", "children")
                deleteRef("SubTopic.crossRef")
                newClass("Person"); newAttr("Person", "name", "EString", 1); newRef("Topic", "author", "Person", false, 1, 1)
                set("MindMap.markers", "lowerBound", 2)
                set("SubTopic.subsubTopics", "containment", false)
            }) {
            expect("Branch nodes", 2, nodes("Branch")); expect("children links", 2, edges("children")); expect("crossRef links", 0, edges("crossRef"))
            expect("Person nodes", 5, nodes("Person")); expect("author links", 5, edges("author")); expect("Marker nodes", 3, nodes("Marker"))
            expect("questions", 3, asked.size); expect("rejected", 0, rejected)
        },
        LabCase("Combinations", "Change the target of a containment reference and create a mandatory reference in the same change",
            "the new owner reference does not exist in the model yet: it must not make the first step fail (APPLY deletes the 2 SubTopics, then CREATE_TARGETS)",
            answers = listOf(APPLY, CREATE),
            change = { retarget("MainTopic.subTopics", "Marker"); newClass("Person"); newRef("MindMap", "owner", "Person", false, 1, 1) }) {
            expect("SubTopic nodes", 0, nodes("SubTopic")); expect("Person nodes", 1, nodes("Person")); expect("rejected", 0, rejected)
        },
        LabCase("Combinations", "Move a reference = delete + create (crossRef from SubTopic to MainTopic)",
            "seen as a deletion (question, links lost) and a creation (optional: nothing to do)",
            answers = listOf(APPLY),
            change = { deleteRef("SubTopic.crossRef"); newRef("MainTopic", "crossRef", "SubTopic", false, 0, 1) }) {
            expect("done", 2, done); expect("crossRef links", 0, edges("crossRef"))
        }
    )

    // ------------------------------------------------------------------ classes et attributs, un changement à la fois
    private fun default(value: String) = Answer(Choice.APPLY_WITH_DEFAULT, value)

    private fun attributes() = listOf(
        LabCase("Elements", "Create a class (Note)",
            "the class appears in the metamodel; the model does not change",
            change = { newClass("Note") }) { expectTrue("class Note in the metamodel", hasClass("Note")); expect("done", 1, done); expect("Note nodes", 0, nodes("Note")) },
        LabCase("Elements", "Rename a class that has instances (Marker -> Tag)",
            "class renamed in the metamodel, labels of the 2 instances renamed in the model",
            change = { set("Marker", "name", "Tag") }) {
            expectTrue("class Tag", hasClass("Tag") && !hasClass("Marker")); expect("Tag nodes", 2, nodes("Tag")); expect("Marker nodes", 0, nodes("Marker"))
        },
        LabCase("Elements", "Create an optional attribute (Topic.color)",
            "attribute added in the metamodel; no value in the model",
            change = { newAttr("Topic", "color", "EString") }) {
            expectTrue("attribute Topic.color", attr("Topic", "color") != null); expect("questions", 0, asked.size)
        },
        LabCase("Elements", "Create a mandatory attribute (Topic.priority), default value 3",
            "attribute added; the 5 topics get priority = 3",
            answers = listOf(default("3")), change = { newAttr("Topic", "priority", "EInt", 1) }) {
            expectTrue("attribute Topic.priority", attr("Topic", "priority") != null)
            expect("topics with priority 3", 5, graph.scalar("MATCH (n) WHERE labels(n)[0] IN ['CentralTopic','MainTopic','SubTopic'] AND n.priority = 3 RETURN count(n)"))
        },
        LabCase("Elements", "Create a mandatory attribute, answer REJECT",
            "no attribute in the metamodel, no value in the model",
            answers = listOf(REJECT), change = { newAttr("Topic", "priority", "EInt", 1) }) {
            expectTrue("metamodel unchanged", metamodelUntouched); expect("topics with a priority", 0, nodesWith("SubTopic", "priority"))
        },
        LabCase("Elements", "Rename an attribute (Topic.name -> label)",
            "renamed in the metamodel; property renamed on the 5 topics",
            change = { set("Topic.name", "name", "label") }) {
            expectTrue("attribute Topic.label", attr("Topic", "label") != null && attr("Topic", "name") == null)
            expect("SubTopic with label", 2, nodesWith("SubTopic", "label")); expect("SubTopic with name", 0, nodesWith("SubTopic", "name"))
        },
        LabCase("Elements", "Delete an attribute that has values (Topic.testNumber), APPLY",
            "removed from the metamodel; property removed from the topics",
            answers = listOf(APPLY), change = { get("Topic").removeChild("eAttributes", get("Topic.testNumber")) },
            prepare = { findAttribute("Topic", "testNumber") }) {
            expectTrue("no attribute testNumber", attr("Topic", "testNumber") == null); expect("SubTopic with testNumber", 0, nodesWith("SubTopic", "testNumber"))
        },
        LabCase("Elements", "Delete an attribute that has values, answer REJECT",
            "attribute and values stay",
            answers = listOf(REJECT), change = { get("Topic").removeChild("eAttributes", get("Topic.testNumber")) },
            prepare = { findAttribute("Topic", "testNumber") }) {
            expectTrue("metamodel unchanged", metamodelUntouched); expect("SubTopic with testNumber", 2, nodesWith("SubTopic", "testNumber"))
        },
        LabCase("Elements", "Change an attribute type when all values convert (Topic.testNumber ELong -> EString)",
            "type changed in the metamodel; values become text",
            change = { set("Topic.testNumber", "eType", "EString") }) {
            expect("type", "EString", attr("Topic", "testNumber")?.type)
            expect("Quebec testNumber is the text 7", 1, graph.scalar("MATCH (n:SubTopic) WHERE n.testNumber = '7' RETURN count(n)"))
        },
        LabCase("Elements", "Change an attribute type when values do not convert (Topic.name EString -> EInt), default 0",
            "type changed; the 5 names become 0",
            answers = listOf(default("0")), change = { set("Topic.name", "eType", "EInt") }) {
            expect("type", "EInt", attr("Topic", "name")?.type)
            expect("SubTopic with name 0", 2, graph.scalar("MATCH (n:SubTopic) WHERE n.name = 0 RETURN count(n)"))
        },
        LabCase("Elements", "Change an attribute type when values do not convert, answer REJECT",
            "type and values stay",
            answers = listOf(REJECT), change = { set("Topic.name", "eType", "EInt") }) {
            expectTrue("metamodel unchanged", metamodelUntouched)
            expect("Quebec still named", 1, graph.scalar("MATCH (n:SubTopic) WHERE n.name = 'Quebec' RETURN count(n)"))
        },
        LabCase("Elements", "Change the lowerBound of an attribute (not supported)",
            "REJECTED; the metamodel keeps the old value",
            change = { set("Topic.note", "lowerBound", 1) }) { expect("rejected", 1, rejected); expectTrue("metamodel unchanged", metamodelUntouched) }
    )

    // ------------------------------------------------------------------ tout ou rien, et cohérence métamodèle / modèle
    private fun atomic() = listOf(
        LabCase("Atomic", "4 changes, only 2 can be migrated: only those 2 reach the metamodel AND the model",
            "crossRef renamed and MainTopic renamed; testNumber kept (refused), marker upper bound kept (breaking)",
            answers = listOf(REJECT),
            prepare = { findAttribute("Topic", "testNumber"); child("Budget", "marker", "urgent2", "Marker", "name" to "urgent2") },
            change = {
                set("SubTopic.crossRef", "name", "related"); set("MainTopic", "name", "Branch")
                get("Topic").removeChild("eAttributes", get("Topic.testNumber")); set("Topic.marker", "upperBound", 1)
            }) {
            expect("done", 2, done); expect("rejected", 2, rejected)
            expectTrue("metamodel: related", ref("SubTopic", "related") != null); expectTrue("metamodel: Branch", hasClass("Branch"))
            expectTrue("metamodel: testNumber kept", attr("Topic", "testNumber") != null); expect("metamodel: marker upper", 5, ref("Topic", "marker")?.upperBound)
            expect("related links", 1, edges("related")); expect("Branch nodes", 2, nodes("Branch"))
            expect("SubTopic testNumber", 2, nodesWith("SubTopic", "testNumber")); expect("marker links", 2, edges("marker"))
        },
        LabCase("Atomic", "A refused change takes the changes that depend on it (keep Topic.author, so keep class Person)",
            "nothing is written: deleting Person would leave author without target",
            answers = listOf(REJECT), prepare = personWithAuthor(), change = { deleteRef("Topic.author"); deleteClass("Person") }) {
            expect("done", 0, done); expect("rejected", 2, rejected); expectTrue("metamodel unchanged", metamodelUntouched)
            expect("Person nodes", 1, nodes("Person")); expect("author links", 1, edges("author"))
        },
        LabCase("Atomic", "A refused change leaves the independent ones (refuse the mandatory reference, keep the new class)",
            "class Person is created, the reference owner is not",
            answers = listOf(REJECT), prepare = { newClass("Note"); node("Alice", "Note") },
            change = { newClass("Person"); newRef("MindMap", "owner", "Person", false, 1, 1) }) {
            expectTrue("class Person", hasClass("Person")); expectTrue("no reference owner", ref("MindMap", "owner") == null); expect("owner links", 0, edges("owner"))
        },
        LabCase("Atomic", "The user does not confirm: nothing is written",
            "metamodel and model unchanged",
            change = { set("SubTopic.crossRef", "name", "related"); set("MainTopic", "name", "Branch") }, confirm = false) {
            expectTrue("not committed", result?.committed == false); expectTrue("metamodel unchanged", metamodelUntouched)
            expect("crossRef links", 1, edges("crossRef")); expect("MainTopic nodes", 2, nodes("MainTopic"))
        },
        LabCase("Atomic", "Failure in the middle of a migration: everything is rolled back",
            "the class rename and the first deletion were already applied when the failure happens: none remains",
            answers = listOf(APPLY), crashAtQuestion = 2,
            // deux suppressions indépendantes : chacune pose sa question, quel que soit l'ordre de lecture du métamodèle
            change = { set("MainTopic", "name", "Branch"); deleteRef("SubTopic.crossRef"); deleteRef("Topic.marker") }) {
            expectTrue("the failure happened", crashed); expectTrue("metamodel unchanged", metamodelUntouched)
            expect("MainTopic nodes", 2, nodes("MainTopic")); expect("crossRef links", 1, edges("crossRef")); expect("marker links", 1, edges("marker"))
        },
        LabCase("Atomic", "A change the co-evolution cannot replay (package name) is reported, the others are applied",
            "the rename is applied; the package keeps its name, and the report says so",
            change = { set("pkg", "name", "otherName"); set("SubTopic.crossRef", "name", "related") }) {
            expect("done", 1, done); expect("rejected", 1, rejected)
            expectTrue("package name kept", graph.scalar("MATCH (p:EPackage {name:'mindMapsLab'}) RETURN count(p)") == 1L)
        },
        LabCase("Atomic", "The API alone, without co-evolution: the metamodel changes, the model is left as it is",
            "NeoMF behaves as before: no question, no rollback",
            prepare = { child("Budget", "marker", "urgent2", "Marker", "name" to "urgent2") },
            change = { set("SubTopic.crossRef", "name", "related"); set("Topic.marker", "upperBound", 1) }, apiOnly = true) {
            expectTrue("metamodel changed", ref("SubTopic", "related") != null); expect("crossRef links", 1, edges("crossRef")); expect("questions", 0, asked.size)
            // le contrôle de conformité voit bien les deux défauts laissés dans le modèle : lien non déclaré, borne dépassée
            val defects = Conformity(graph).violations(mm).values.map { it.toString() }
            expectTrue("2 defects seen by the conformity check: $defects", defects.size == 2)
        }
    )

    // ------------------------------------------------------------------ garde-fous : ne rien détruire, ne pas planter
    private fun safety() = listOf(
        LabCase("Safety", "Swap attribute names between a class and its sub-class (Topic.name <-> SubTopic.label)",
            "both renames are refused: on a SubTopic one value would overwrite the other",
            prepare = { newAttr("SubTopic", "label", "EString"); child("Destinations", "subTopics", "Lyon", "SubTopic", "name" to "Lyon", "label" to "L") },
            change = { set("Topic.name", "name", "label"); set("SubTopic.label", "name", "name") }) {
            expect("done", 0, done); expect("rejected", 2, rejected); expectTrue("metamodel unchanged", metamodelUntouched)
            expect("Lyon keeps name and label", 1, graph.scalar("MATCH (n:SubTopic {name:'Lyon', label:'L'}) RETURN count(n)"))
        },
        LabCase("Safety", "Invalid default value for a type change (Topic.name EString -> EInt, default 'zero')",
            "the type change is refused and the names stay; the rename of crossRef is applied",
            answers = listOf(default("zero")),
            change = { set("Topic.name", "eType", "EInt"); set("SubTopic.crossRef", "name", "related") }) {
            expect("done", 1, done); expect("rejected", 1, rejected); expect("type", "EString", attr("Topic", "name")?.type)
            expect("Quebec still named", 1, graph.scalar("MATCH (n:SubTopic) WHERE n.name = 'Quebec' RETURN count(n)"))
        },
        LabCase("Safety", "Invalid default value for a new mandatory attribute (Topic.priority EInt, default 'zero')",
            "only that change is refused; the rename of crossRef is applied",
            answers = listOf(default("zero")),
            change = { newAttr("Topic", "priority", "EInt", 1); set("SubTopic.crossRef", "name", "related") }) {
            expect("done", 1, done); expect("rejected", 1, rejected); expectTrue("no attribute priority", attr("Topic", "priority") == null)
            expect("related links", 1, edges("related"))
        },
        LabCase("Safety", "Remove the target of a reference without giving another one (SubTopic.crossRef)",
            "refused (the reference keeps its target); the rename of MainTopic is applied",
            change = { dropTarget("SubTopic.crossRef"); set("MainTopic", "name", "Branch") }) {
            expect("done", 1, done); expect("rejected", 1, rejected); expectTrue("crossRef keeps a target", ref("SubTopic", "crossRef")?.target != null)
            expectTrue("class Branch", hasClass("Branch")); expect("crossRef links", 1, edges("crossRef"))
        },
        LabCase("Safety", "Rename a reference in a metamodel that already had a defect (Topic.marker 9..5)",
            "nothing is written, and the report says why (no crash)",
            prepare = { set("Topic.marker", "lowerBound", 9) },
            change = { set("Topic.marker", "name", "tag") }) {
            expectTrue("an answer, not committed", result?.committed == false); expectTrue("metamodel unchanged", metamodelUntouched)
            expect("marker links", 1, edges("marker"))
        },
        LabCase("Safety", "Rename a class whose name is also used by another metamodel (Marker -> Tag)",
            "refused: the label cannot tell the two metamodels apart; the other rename is applied",
            prepare = { classOfAnotherMetamodel("Marker"); node("Foreign", "Marker", "name" to "foreign") },
            change = { set("Marker", "name", "Tag"); set("MainTopic", "name", "Branch") }) {
            expect("done", 1, done); expect("rejected", 1, rejected); expectTrue("class Marker kept", hasClass("Marker"))
            expect("Marker nodes", 3, nodes("Marker"))
        },
        LabCase("Safety", "Delete a class whose name is also used by another metamodel (Marker and its 2 references)",
            "the references and the markers of this model are deleted; the class is kept, the other metamodel's node stays",
            answers = listOf(APPLY, APPLY),
            prepare = { classOfAnotherMetamodel("Marker"); node("Foreign", "Marker", "name" to "foreign") },
            change = { deleteRef("MindMap.markers"); deleteRef("Topic.marker"); deleteClass("Marker") }) {
            expect("done", 2, done); expect("rejected", 1, rejected); expectTrue("class Marker kept", hasClass("Marker"))
            expect("Marker nodes (the foreign one)", 1, nodes("Marker"))
        }
    )
}
