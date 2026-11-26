package com.synder.cruise.delivery.prompts

/**
 * How a placeholder's value is put into the template — fixed by the code, never by whoever edits the text. The three
 * reproduce how the prompts were assembled before they were templates, byte for byte ([PromptTemplateRenderer]):
 * - [BLOCK]: the value's later lines move with the template's own lines — a document's section list, a filing line.
 * - [RAW]: the value goes in as it is — a key, a number, a one-line sentence, and the context block, whose column-0
 *   lines are what the prompts have always left the template's lines indented around.
 * - [LATE]: the value goes in after the template's indentation was settled, its later lines exactly as they are.
 */
enum class PlaceholderMode { BLOCK, RAW, LATE }
