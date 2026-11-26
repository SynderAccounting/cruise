import axios from "axios";
import { apiClient } from "@/shared/api/client";

/** What the wizard sends: the organization and its first project — one call makes both. */
export interface CreateOrganizationRequest {
  name: string;
  website: string | null;
  project: { name: string; key: string };
}

/** The organization a new person's wizard made — only what the UI reads; the DTO may carry more. */
export interface NewOrganization {
  id: string;
  /** Its name in addresses (`/o/{slug}`). */
  slug?: string;
  name: string;
  website: string | null;
}

/** The first project the wizard made, when it worked. */
export interface NewProject {
  id: string;
  key: string;
  name: string;
}

export interface CreateOrganizationResponse {
  organization: NewOrganization;
  project: NewProject | null;
  /** Set only when the organization was made but its first project was not; the checklist offers "Create project". */
  projectProblem: string | null;
}

/**
 * The wizard's refusal codes (`{message, code}`): EMAIL_NOT_VERIFIED (403), SIGNUP_NOT_OPEN (409, a person in no
 * organization while sign-up is not open) and ORGANIZATION_LIMIT (409, "You can create up to {n} organizations").
 */
export type OrganizationRefusalCode = "EMAIL_NOT_VERIFIED" | "SIGNUP_NOT_OPEN" | "ORGANIZATION_LIMIT";

export const onboardingApi = {
  create: (data: CreateOrganizationRequest) =>
    apiClient.post<CreateOrganizationResponse>("/api/organizations", data).then((r) => r.data),
};

/** The refusal's code of a failed `createOrganization` call; undefined for anything else (a 400 or 429, say). */
export function organizationRefusalCode(error: unknown): OrganizationRefusalCode | undefined {
  if (!axios.isAxiosError(error)) return undefined;
  const code = (error.response?.data as { code?: unknown } | undefined)?.code;
  return typeof code === "string" ? (code as OrganizationRefusalCode) : undefined;
}

/** `OrganizationProfile.WEBSITE` (server, Kotlin `Regex.matches` — anchored both ends already): `http(s)://` and a host
 *  with a dot, no spaces. Must stay identical to the server's, or a value can pass here and still be refused at Create. */
const WEBSITE = /^https?:\/\/[^\s/?#]+\.\S*$/i;

/** `OrganizationProfile.WEBSITE_MAX_LENGTH`: `organizations.website` is varchar(255). */
const WEBSITE_MAX_LENGTH = 255;

/** `OrganizationProfile.WEBSITE_PROBLEM`, verbatim. */
const WEBSITE_PROBLEM = "The website is an http:// or https:// address";

/** Why [website] cannot be the organization's website — empty is fine, it is optional; null when it can. */
export function websiteProblem(website: string): string | null {
  const trimmed = website.trim();
  if (!trimmed) return null;
  if (!WEBSITE.test(trimmed) || trimmed.length > WEBSITE_MAX_LENGTH) return WEBSITE_PROBLEM;
  return null;
}
