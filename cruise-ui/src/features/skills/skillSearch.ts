import type { LibrarySkill, SkillCollection } from "./types";

/** A collection as the Skills page shows it: the collection, and the skills of it a search leaves in sight. */
export interface ShownCollection {
  collection: SkillCollection;
  skills: LibrarySkill[];
}

/** The words of a search, in lower case: none for an empty one. */
export function searchWords(query: string): string[] {
  return query
    .toLowerCase()
    .split(/\s+/)
    .filter((word) => word !== "");
}

/**
 * What of [collections] a search for [words] leaves in sight, in collection [chosen] alone, or in all of them when it is
 * null: each skill whose name, description and collection's name hold every word between them, in the collections that
 * have one — and a collection with no skill while its name holds them. With no words, every skill stays.
 */
export function searchLibrary(collections: readonly SkillCollection[], words: readonly string[], chosen: string | null): ShownCollection[] {
  const holdsAll = (...texts: (string | null)[]) => {
    const text = texts.join("\n").toLowerCase();
    return words.every((word) => text.includes(word));
  };
  return collections.flatMap((collection) => {
    if (chosen !== null && collection.id !== chosen) return [];
    const skills = collection.skills.filter((skill) => holdsAll(collection.name, skill.name, skill.description));
    return skills.length > 0 || holdsAll(collection.name) ? [{ collection, skills }] : [];
  });
}
