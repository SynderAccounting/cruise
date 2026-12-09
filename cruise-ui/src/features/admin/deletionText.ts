import type { ProjectDeletionResult } from "./deletionApi";

/** The result block's second sentence: the folder and S3 documents are removed in the background, never on the request —
 *  listing the S3 keys can fail, and a project with none answers [documentsQueued] null rather than 0. */
export function cleanupMessage(result: ProjectDeletionResult): string {
  if (result.documentsKept) return "Its folder is being removed in the background. Its documents in S3 are kept.";
  if (result.documentsProblem) return `Its folder is being removed in the background. ${result.documentsProblem}`;
  if (!result.documentsQueued) return "Its folder is being removed in the background — no documents in S3.";
  return `Its folder and ${result.documentsQueued} document${result.documentsQueued === 1 ? "" : "s"} in S3 are being removed in the background — see Platform audit for the result.`;
}
