import axios from "axios";
import { useToast } from "../hooks/useToast";
import { apiClient } from "./client";
import { apiErrorMessage } from "./errorMessage";

/** The file name a Content-Disposition header gives — `filename*=UTF-8''…` first, then `filename="…"` — or null. */
function fileNameOf(contentDisposition: unknown): string | null {
  if (typeof contentDisposition !== "string") return null;
  const encoded = /filename\*\s*=\s*UTF-8''([^;]+)/i.exec(contentDisposition);
  if (encoded) {
    try {
      return decodeURIComponent(encoded[1].trim());
    } catch {
      // Not valid percent-encoding: the plain name, if there is one, will do.
    }
  }
  const plain = /filename\s*=\s*(?:"([^"]*)"|([^;]+))/i.exec(contentDisposition);
  const name = (plain?.[1] ?? plain?.[2])?.trim();
  return name || null;
}

/** A failed blob request's body is a Blob: read as the JSON the portal answers errors with, so the message can be shown. */
async function readable(error: unknown): Promise<unknown> {
  if (axios.isAxiosError(error) && error.response?.data instanceof Blob) {
    const text = await error.response.data.text();
    try {
      error.response.data = JSON.parse(text);
    } catch {
      error.response.data = text;
    }
  }
  return error;
}

/**
 * Downloads the file at `url`, an API path, through the API client — with the access token every call carries,
 * refreshed when it has expired — and hands it to the browser to save as `fileName`, or as the response's
 * Content-Disposition names it. A failure is said in a toast.
 *
 * Not a plain link: the browser would navigate there without the token, and the HTTP session alone would have to say
 * who is asking. The portal keeps no token's user in a session: a password sign-in has none at all, and a Google one
 * ends with a restart of the portal, or half an hour after the sign-in, since the API calls carry a token instead.
 */
export async function downloadFile(url: string, fileName?: string): Promise<void> {
  try {
    const response = await apiClient.get<Blob>(url, { responseType: "blob" });
    const name = fileName ?? fileNameOf(response.headers["content-disposition"]) ?? url.split("?")[0].split("/").pop() ?? "download";
    const objectUrl = URL.createObjectURL(response.data);
    const link = document.createElement("a");
    link.href = objectUrl;
    link.download = name;
    document.body.appendChild(link);
    link.click();
    link.remove();
    // Released a while after the click rather than at once: a browser still reading the file would lose it.
    setTimeout(() => URL.revokeObjectURL(objectUrl), 60_000);
  } catch (error) {
    useToast.getState().add({
      type: "error",
      title: "Download failed",
      message: apiErrorMessage(await readable(error), "Could not download the file."),
    });
  }
}
