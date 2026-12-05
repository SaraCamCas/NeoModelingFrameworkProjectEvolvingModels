package geodes.sms.nmf.evolution.pipeline

import geodes.sms.neo4j.io.controllers.IGraphManager

fun migrate(model: IGraphManager, before: MetamodelSnapshot, after: MetamodelSnapshot, decider: Decider = ConsoleDecider): List<String> = execute(diff(before, after), model, decider)