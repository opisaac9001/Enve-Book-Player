export function createOnboarding(ui) {
  const { api, node, title, quiet, panel, line, input, button, form, toast, day, dateTime, cover, hashParam } = ui;

  const invitation = () => ({ signup: hashParam("invite"), club: hashParam("join") });

  function pageLink(parameters) {
    const url = new URL("/", location.href);
    url.hash = new URLSearchParams(parameters).toString();
    return url.href;
  }

  // The apps only follow a link that names this server, so the origin always travels with the codes.
  function appLink(signup, club) {
    const parameters = new URLSearchParams({ origin: location.origin, ...(club ? { code: club } : {}), ...(signup ? { invitation: signup } : {}) });
    return "enve-book://club/" + (club ? "join" : "signup") + "?" + parameters;
  }

  function clubCodeFrom(text) {
    const value = text.trim();
    if (!value) return null;
    const hash = value.includes("#") ? value.slice(value.indexOf("#") + 1) : value.includes("?") ? value.slice(value.indexOf("?") + 1) : "";
    const parameters = new URLSearchParams(hash);
    return (parameters.get("join") ?? parameters.get("code") ?? value).replace(/[\s-]/gu, "").toUpperCase();
  }

  function journey(current) {
    const steps = ["Your profile", "Join the club", "Start reading"];
    return node("ol", { class: "journey", "aria-label": "Steps to join" }, steps.map((text, index) =>
      node("li", { "aria-current": index === current ? "step" : undefined, class: index < current ? "done" : undefined },
        node("span", { class: "sr-only" }, index < current ? "Done: " : index === current ? "Current step: " : ""), text)));
  }

  function landingHeader(signedIn) {
    const { signup, club } = invitation();
    if (!signup && !club) {
      return node("header", {}, node("span", { class: "eyebrow" }, "Read together"), node("h1", {}, "A place to read together"));
    }
    return node("header", {}, node("span", { class: "eyebrow" }, club ? "Club invitation" : "Invitation"),
      node("h1", {}, club ? "You’re invited to a book club" : "You’re invited to join"),
      quiet("This invitation is for " + location.host + "."),
      club && journey(signedIn ? 1 : 0));
  }

  function signupGuidance(registration, joinsInOneStep) {
    const { signup, club } = invitation();
    if (registration === "closed") return club && quiet("This instance is not creating new profiles. If you already have one, sign in and you will join the club next.");
    if (registration === "invite" && !signup) {
      return quiet(club ? "This link invites you to a club. New profiles here also need a sign-up invitation from whoever runs the instance; enter its code below, or sign in if you already have a profile." :
        "Sign-ups need an invitation code from whoever runs this instance. Club invitations are separate and come after you have a profile.");
    }
    if (club) {
      return quiet((joinsInOneStep ? "Create your profile and you will join the club in the same step." : "Create your profile and you will be asked to join the club right after.") +
        " Already have a profile? Sign in instead.");
    }
    return registration === "invite" ? quiet("Your sign-up invitation is filled in below.") : null;
  }

  function joinPanel(me, onJoined, onSkip) {
    const { club } = invitation();
    return node("div", { class: "auth stack" }, landingHeader(true),
      panel(title("Join this club"),
        quiet("You are signed in as " + me.name + ". Members of the club will see the name below, your check-ins and anything you choose to share. Automatic progress is a separate choice you make later."),
        form("Join club", async (data) => {
          const name = data.get("name").trim();
          const result = await api("clubs/join", "POST", { code: data.get("code"), ...(name === me.name ? {} : { name }) });
          await onJoined(result.id);
        }, input("Invite code", "code", { required: true, value: club, autocomplete: "off", autocapitalize: "characters" }),
        input("Name to show in this club", "name", { required: true, value: me.name, maxlength: 36, autocomplete: "nickname" })),
        button("Not now", onSkip)));
  }

  function welcomePanel(club, { openPlan, openDiscussion, dismiss }) {
    const next = club.nextCheckpoint;
    return node("section", { class: "panel welcome", "aria-labelledby": "welcome-heading" },
      node("div", { class: "between" }, node("div", {}, node("span", { class: "eyebrow" }, "Welcome"), node("h2", { id: "welcome-heading" }, "You’re in " + club.name)),
        button("Dismiss", dismiss, { "aria-label": "Dismiss the welcome" })),
      journey(2),
      club.currentTitle ? node("div", { class: "book" }, cover({ title: club.currentTitle, author: club.currentAuthor }, { large: true }),
        node("div", {}, node("span", { class: "eyebrow" }, "Now reading"), node("strong", {}, club.currentTitle), club.currentAuthor && quiet(club.currentAuthor),
          next ? node("p", {}, "Next checkpoint: ", node("strong", {}, next.label), next.dueAt ? [", due ", node("time", { datetime: new Date(next.dueAt).toISOString() }, dateTime(next.dueAt))] : ".") :
            quiet("There is no checkpoint waiting for you."),
          line(button("See the reading plan", openPlan, { class: "primary" }), button("Open the discussion", openDiscussion)))) :
        quiet("The host hasn’t chosen a book yet. You will find it under Reading when they do."));
  }

  const copyButton = (text, value, done) => navigator.clipboard && button(text, async () => { await navigator.clipboard.writeText(value); toast(done); });

  function clubInvitationDetails(response, { registration, admin, revoke }) {
    const url = pageLink({ join: response.code });
    const welcome = node("div", { class: "stack" });
    const reach = registration === "open" ? "Anyone with this link can create a profile here and join the club in one step." :
      registration === "invite" ? "People who already have a profile here can join with this link. Someone new also needs a sign-up invitation from an administrator" +
        (admin ? "; create a welcome link below to send both at once." : "; ask an administrator for a welcome link that carries both.") :
        "Only people who already have a profile here can use this link; the instance is not creating new profiles.";
    return [input("Invitation link", "invite", { readonly: true, value: url }),
      quiet("Invite code: " + response.code + " · Expires " + day(response.expiresAt)),
      quiet(reach),
      line(copyButton("Copy link", url, "Invitation copied."), copyButton("Copy link for the Enve app", appLink(null, response.code), "App link copied."),
        button("Revoke invitation", revoke, { class: "danger" })),
      admin && registration === "invite" && node("details", {}, node("summary", {}, "Create a welcome link for someone new"),
        quiet("A welcome link carries a sign-up invitation tied to this club. It stops working if the club invitation above is revoked."),
        form("Create welcome link", async (data) => {
          const created = await api("admin/invitations", "POST", { expiresInDays: Number(data.get("days")), maxUses: Number(data.get("uses")), clubCode: response.code });
          welcome.replaceChildren(...welcomeLinks(created, response.code));
        }, input("Days until it expires", "days", { type: "number", min: 1, max: 30, value: 7, required: true }),
        input("How many people can use it", "uses", { type: "number", min: 1, max: 100, value: 1, required: true })), welcome)];
  }

  function welcomeLinks(created, clubCode) {
    const url = pageLink({ invite: created.code, ...(clubCode ? { join: clubCode } : {}) });
    return [input(clubCode ? "Welcome link (sign-up and join)" : "New invitation link", "link", { readonly: true, value: url }),
      quiet("Code: " + created.code + " · Expires " + day(created.expiresAt) + " · " + created.maxUses + (created.maxUses === 1 ? " sign-up" : " sign-ups") +
        (created.clubName ? " · joins " + created.clubName : "") + ". Share it privately; the code is not shown again."),
      line(copyButton("Copy link", url, "Invitation copied."), copyButton("Copy link for the Enve app", appLink(created.code, clubCode), "App link copied."))];
  }

  return { invitation, landingHeader, signupGuidance, joinPanel, welcomePanel, clubInvitationDetails, welcomeLinks, clubCodeFrom };
}
