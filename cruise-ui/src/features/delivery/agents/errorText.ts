/** What a failed call of the agents' API said: the server's message, else the error's own, else "Request failed". */
export function errorText(e: unknown): string {
  const anyErr = e as { response?: { data?: { message?: string } }; message?: string };
  return anyErr?.response?.data?.message ?? anyErr?.message ?? "Request failed";
}
