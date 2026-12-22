package ru.e1173.nookast.testing

import org.json.JSONArray
import org.json.JSONObject

/**
 * The part of an OpenAPI 3.1 description the app relies on, compared with what the app really sends
 * and reads (PP-02). Every answer is a list of readable problems; an empty list is a match.
 */
class OpenApiContract(private val spec: JSONObject) {
    val version: String get() = spec.getJSONObject("info").getString("version")

    /** A request as the server would see it: [path] without the query, [query] names only. */
    fun problemsOfRequest(method: String, path: String, query: Set<String>, body: JSONObject?): List<String> {
        val label = "$method $path"
        val template = template(path) ?: return listOf("$label: no such route")
        val operation = spec.getJSONObject("paths").getJSONObject(template).optJSONObject(method.lowercase())
            ?: return listOf("$label: the route has no $method")
        val problems = mutableListOf<String>()
        operation.optJSONArray("parameters").objects().filter { it.optString("in") == "query" }.let { declared ->
            declared.filter { it.optBoolean("required") && it.getString("name") !in query }
                .forEach { problems += "$label: query «${it.getString("name")}» is required and not sent" }
            (query - declared.map { it.getString("name") }.toSet()).forEach { problems += "$label: query «$it» is unknown to the server" }
        }
        val schema = operation.optJSONObject("requestBody")?.let(::jsonSchema)
        when {
            schema != null && body != null -> problems += mismatches(body, schema, "$label: body")
            schema != null -> problems += "$label: the server wants a body and none is sent"
            body != null -> problems += "$label: a body is sent and the server wants none"
        }
        return problems
    }

    /** [fields] are paths such as `data[].episodeid` with the JSON type the parser expects there. */
    fun problemsOfAnswer(method: String, path: String, fields: Map<String, String>): List<String> {
        val label = "$method $path"
        val schema = answerSchema(method, path) ?: return listOf("$label: no described answer")
        return fields.mapNotNull { (field, type) ->
            val found = field.split(".").fold<String, JSONObject?>(schema) { at, name ->
                val property = at?.let(::resolve)?.optJSONObject("properties")?.optJSONObject(name.removeSuffix("[]"))?.let(::resolve)
                if (name.endsWith("[]")) property?.optJSONObject("items") else property
            }?.let(::resolve)
            when {
                found == null -> "$label: answer «$field» is gone"
                found.length() > 0 && type !in types(found) -> "$label: answer «$field» is ${types(found)}, the app reads $type"
                else -> null
            }
        }
    }

    /** True when the server does not describe the answer at all (`schema: {}`), so only its source can tell. */
    fun answerIsUndescribed(method: String, path: String): Boolean = answerSchema(method, path)?.length() == 0

    private fun answerSchema(method: String, path: String): JSONObject? = template(path)
        ?.let { spec.getJSONObject("paths").getJSONObject(it).optJSONObject(method.lowercase()) }
        ?.optJSONObject("responses")?.optJSONObject("200")?.let(::jsonSchema)

    private fun template(path: String): String? {
        val paths = spec.getJSONObject("paths")
        if (paths.has(path)) return path
        val parts = path.split("/")
        return paths.keys().asSequence().firstOrNull { candidate ->
            val named = candidate.split("/")
            named.size == parts.size && named.indices.all { named[it] == parts[it] || named[it].startsWith("{") }
        }
    }

    private fun jsonSchema(holder: JSONObject): JSONObject? =
        holder.optJSONObject("content")?.optJSONObject("application/json")?.optJSONObject("schema")?.let(::resolve)

    private fun mismatches(value: Any, declared: JSONObject, at: String): List<String> {
        val schema = resolve(declared)
        if (schema.length() == 0) return emptyList()
        val actual = typeOf(value)
        val allowed = types(schema)
        if (actual !in allowed && !(actual == "integer" && "number" in allowed)) return listOf("$at is $actual, the server wants $allowed")
        return when (value) {
            is JSONObject -> {
                val properties = schema.optJSONObject("properties") ?: return emptyList()
                val missing = schema.optJSONArray("required").strings().filterNot(value::has).map { "$at «$it» is required and not sent" }
                missing + value.keys().asSequence().toList().flatMap { name ->
                    properties.optJSONObject(name)?.let { mismatches(value.get(name), it, "$at «$name»") } ?: listOf("$at «$name» is unknown to the server")
                }
            }
            is JSONArray -> schema.optJSONObject("items")?.let { items ->
                (0 until value.length()).flatMap { mismatches(value.get(it), items, "$at[$it]") }
            }.orEmpty()
            else -> emptyList()
        }
    }

    /** Follows `$ref` and the nullable form `oneOf: [null, X]`. */
    private fun resolve(schema: JSONObject): JSONObject {
        schema.optString("\$ref").takeIf(String::isNotEmpty)?.let { ref ->
            return resolve(spec.getJSONObject("components").getJSONObject("schemas").getJSONObject(ref.substringAfterLast("/")))
        }
        val options = (schema.optJSONArray("oneOf") ?: schema.optJSONArray("anyOf")).objects().filter { it.optString("type") != "null" }
        return options.singleOrNull()?.let(::resolve) ?: schema
    }

    private fun types(schema: JSONObject): List<String> = when (val type = schema.opt("type")) {
        is String -> listOf(type)
        is JSONArray -> type.strings()
        else -> if (schema.has("properties")) listOf("object") else emptyList()
    }

    private fun typeOf(value: Any): String = when (value) {
        is JSONObject -> "object"
        is JSONArray -> "array"
        is Boolean -> "boolean"
        is Int, is Long -> "integer"
        is Number -> "number"
        JSONObject.NULL -> "null"
        else -> "string"
    }

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map(::getString)
}
