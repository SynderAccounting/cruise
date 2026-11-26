import {Suspense} from "react";
import {Navigate, Outlet, Route, RouterProvider, createBrowserRouter, createRoutesFromElements} from "react-router-dom";
import {QueryClient, QueryClientProvider} from "@tanstack/react-query";
import {Layout} from "./Layout";
import {AdminShell} from "./AdminShell";
import {FORMER_CHAT_ADDRESS, ToChat, ToLastProject, ToOrgPage, ToProjectByKey, ToProjectOf} from "./LegacyRedirect";
import {OrgScope, ToOrgStart} from "./OrgScope";
import {PageNotFound} from "./PageNotFound";
import {RouteError} from "./RouteError";
import {ProjectScope} from "./ProjectScope";
import {ProtectedRoute} from "@/shared/ui/ProtectedRoute";
import {ACCOUNT_ROUTES, ADMIN_ROUTES, LEGACY_ROUTES, ORG_PAGES, ORG_ROUTE, PROFILE_ROUTE, PROJECT_ROUTE} from "@/shared/routes";
import {HomePage} from "@/pages/HomePage";
import {LoginPage} from "@/pages/LoginPage";
import {OAuth2CallbackPage} from "@/pages/OAuth2CallbackPage";
import {ErrorBoundary} from "@/shared/ui/ErrorBoundary";
import {PageSkeleton} from "@/shared/ui/Skeleton";
import {lazyPage} from "./lazyPage";
import {WebSocketProvider} from "@/shared/hooks/useWebSocket";

/**
 * The pages a person does not land on first, each downloaded when it is first opened: the Dashboard and the sign-in page come
 * with the portal, so the first screen downloads only what it shows.
 */
const SettingsPage = lazyPage(() => import("@/pages/SettingsPage").then((m) => m.SettingsPage));
const AuditPage = lazyPage(() => import("@/pages/AuditPage").then((m) => m.AuditPage));
const SignupPage = lazyPage(() => import("@/pages/SignupPage").then((m) => m.SignupPage));
const VerifyEmailPage = lazyPage(() => import("@/pages/VerifyEmailPage").then((m) => m.VerifyEmailPage));
const ForgotPasswordPage = lazyPage(() => import("@/pages/ForgotPasswordPage").then((m) => m.ForgotPasswordPage));
const ConfirmSignInPage = lazyPage(() => import("@/pages/ConfirmSignInPage").then((m) => m.ConfirmSignInPage));
const ResetPasswordPage = lazyPage(() => import("@/pages/ResetPasswordPage").then((m) => m.ResetPasswordPage));
const SetupPage = lazyPage(() => import("@/pages/SetupPage").then((m) => m.SetupPage));
const WelcomePage = lazyPage(() => import("@/pages/WelcomePage").then((m) => m.WelcomePage));
const NewOrganizationPage = lazyPage(() => import("@/pages/NewOrganizationPage").then((m) => m.NewOrganizationPage));
const MembersPage = lazyPage(() => import("@/pages/MembersPage").then((m) => m.MembersPage));
const ProjectsPage = lazyPage(() => import("@/pages/ProjectsPage").then((m) => m.ProjectsPage));
const OrgSettingsPage = lazyPage(() => import("@/pages/OrgSettingsPage").then((m) => m.OrgSettingsPage));
const GetStartedPage = lazyPage(() => import("@/pages/GetStartedPage").then((m) => m.GetStartedPage));
const AdminOrganizationsPage = lazyPage(() => import("@/pages/AdminOrganizationsPage").then((m) => m.AdminOrganizationsPage));
const AdminOrganizationPage = lazyPage(() => import("@/pages/AdminOrganizationPage").then((m) => m.AdminOrganizationPage));
const AdminPeoplePage = lazyPage(() => import("@/pages/AdminPeoplePage").then((m) => m.AdminPeoplePage));
const AdminSettingsPage = lazyPage(() => import("@/pages/AdminSettingsPage").then((m) => m.AdminSettingsPage));
const AdminAuditPage = lazyPage(() => import("@/pages/AdminAuditPage").then((m) => m.AdminAuditPage));
const InvitationPage = lazyPage(() => import("@/pages/InvitationPage").then((m) => m.InvitationPage));
const CliLoginPage = lazyPage(() => import("@/pages/CliLoginPage").then((m) => m.CliLoginPage));
const DeliveryPage = lazyPage(() => import("@/pages/DeliveryPage").then((m) => m.DeliveryPage));
const ChatPage = lazyPage(() => import("@/pages/ChatPage").then((m) => m.ChatPage));
const ProjectPeoplePage = lazyPage(() => import("@/pages/ProjectPeoplePage").then((m) => m.ProjectPeoplePage));
const ProfilePage = lazyPage(() => import("@/pages/ProfilePage").then((m) => m.ProfilePage));

const queryClient = new QueryClient({
    defaultOptions: {
        queries: {
            staleTime: 30_000,
            retry: 1,
        },
    },
});

/**
 * The routes, as a data router: `useBlocker` (a page that asks before it is left with unsaved changes) needs one. The route
 * tree is the same JSX as before; the pathless root route only adds the error page for an error thrown while a route
 * renders — the data router catches those itself, so the ErrorBoundary around it no longer sees them.
 */
const router = createBrowserRouter(
    createRoutesFromElements(
        <Route
            element={
                // A page outside the shells while its code downloads; inside one, the shell's own place holds it.
                <Suspense fallback={<PageSkeleton/>}>
                    <Outlet/>
                </Suspense>
            }
            errorElement={<RouteError/>}
        >
            <Route path={ACCOUNT_ROUTES.signIn} element={<LoginPage/>}/>
            <Route path={ACCOUNT_ROUTES.signUp} element={<SignupPage/>}/>
            <Route path={ACCOUNT_ROUTES.verifyEmail} element={<VerifyEmailPage/>}/>
            <Route path={ACCOUNT_ROUTES.forgotPassword} element={<ForgotPasswordPage/>}/>
            <Route path={ACCOUNT_ROUTES.resetPassword} element={<ResetPasswordPage/>}/>
            <Route path={ACCOUNT_ROUTES.setup} element={<SetupPage/>}/>
            <Route path={ACCOUNT_ROUTES.confirmSignIn} element={<ConfirmSignInPage/>}/>
            <Route path="/oauth2/callback" element={<OAuth2CallbackPage/>}/>
            <Route path="/cli/login" element={<CliLoginPage/>}/>
            {/* Invitation: an invitation link, signed in or not — never behind ProtectedRoute. */}
            <Route path={ACCOUNT_ROUTES.invite} element={<InvitationPage/>}/>
            {/* A signed-in person with nowhere to go yet — outside the app's shell. */}
            <Route
                path={ACCOUNT_ROUTES.welcome}
                element={
                    <ProtectedRoute>
                        <WelcomePage/>
                    </ProtectedRoute>
                }
            />
            {/* The organization wizard — outside the app's shell too, a person has none yet. */}
            <Route
                path={ACCOUNT_ROUTES.newOrganization}
                element={
                    <ProtectedRoute>
                        <NewOrganizationPage/>
                    </ProtectedRoute>
                }
            />
            {/* The platform admin's own shell, ADMIN only — a sibling of the app's shell, not nested in it.
                AdminShell itself waits for a fresh read of the person before deciding the role, so a deep link works
                on the first visit too (see its own doc comment). */}
            <Route
                element={
                    <ProtectedRoute>
                        <AdminShell/>
                    </ProtectedRoute>
                }
            >
                <Route path={ADMIN_ROUTES.home} element={<Navigate to={ADMIN_ROUTES.organizations} replace/>}/>
                <Route path={ADMIN_ROUTES.organizations} element={<AdminOrganizationsPage/>}/>
                <Route path={ADMIN_ROUTES.organization(":id")} element={<AdminOrganizationPage/>}/>
                <Route path={ADMIN_ROUTES.people} element={<AdminPeoplePage/>}/>
                <Route path={ADMIN_ROUTES.settings} element={<AdminSettingsPage/>}/>
                <Route path={ADMIN_ROUTES.audit} element={<AdminAuditPage/>}/>
            </Route>
            <Route
                element={
                    <ProtectedRoute>
                        <Layout/>
                    </ProtectedRoute>
                }
            >
                {/* An organization's pages, under its address: its own, and its projects'. */}
                <Route path={ORG_ROUTE} element={<OrgScope/>}>
                    <Route index element={<ToOrgStart/>}/>
                    {/* A project's pages, under its address. */}
                    <Route path={PROJECT_ROUTE} element={<ProjectScope/>}>
                        <Route index element={<HomePage/>}/>
                        <Route path="delivery" element={<DeliveryPage/>}/>
                        <Route path="delivery/:issueKey" element={<DeliveryPage/>}/>
                        <Route path="chat" element={<ChatPage/>}/>
                        <Route path="chat/:chatId" element={<ChatPage/>}/>
                        {/* The section's old addresses open the same page. */}
                        <Route path={FORMER_CHAT_ADDRESS.inProject} element={<ToChat/>}/>
                        <Route path={FORMER_CHAT_ADDRESS.inProjectChat} element={<ToChat/>}/>
                        <Route path="settings" element={<SettingsPage/>}/>
                        <Route path="audit" element={<AuditPage/>}/>
                        {/* Its project managers' and the organization's managers'. */}
                        <Route path="people" element={<ProjectPeoplePage/>}/>
                        <Route path="*" element={<PageNotFound/>}/>
                    </Route>
                    {/* The organization's own pages, outside any project. */}
                    <Route path={ORG_PAGES.members} element={<MembersPage/>}/>
                    <Route path={ORG_PAGES.projects} element={<ProjectsPage/>}/>
                    <Route path={ORG_PAGES.settings} element={<OrgSettingsPage/>}/>
                    <Route path={ORG_PAGES.getStarted} element={<GetStartedPage/>}/>
                    <Route path="*" element={<PageNotFound/>}/>
                </Route>
                {/* The person's own account, whichever organization the tab has open: under none. */}
                <Route path={PROFILE_ROUTE} element={<ProfilePage/>}/>
                {/* The old addresses open the same page in the right organization. */}
                <Route path={LEGACY_ROUTES.project} element={<ToProjectByKey/>}/>
                <Route path={LEGACY_ROUTES.org} element={<ToOrgPage/>}/>
                {/* The old addresses open the same page of the right project. */}
                <Route path={LEGACY_ROUTES.home} element={<ToLastProject section=""/>}/>
                <Route path={LEGACY_ROUTES.delivery} element={<ToLastProject section="delivery"/>}/>
                <Route path={LEGACY_ROUTES.task} element={<ToProjectOf kind="task"/>}/>
                {/* The chat section's former addresses, without a project, open the same page. */}
                <Route path={FORMER_CHAT_ADDRESS.list} element={<ToLastProject section="chat"/>}/>
                <Route path={FORMER_CHAT_ADDRESS.chat} element={<ToProjectOf kind="chat"/>}/>
                {/* Any other address, beside the sidebar; signed out, it goes to the sign-in page as the rest do. */}
                <Route path="*" element={<PageNotFound/>}/>
            </Route>
        </Route>,
    ),
);

export function App() {
    return (
        <ErrorBoundary>
            <QueryClientProvider client={queryClient}>
                <WebSocketProvider>
                    <RouterProvider router={router}/>
                </WebSocketProvider>
            </QueryClientProvider>
        </ErrorBoundary>
    );
}
