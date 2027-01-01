// Connects the app's own rules to the shared vectors in ../spec (Node strips the TypeScript types).
import { answerCode, sendCode } from "../src/rules/beeper.ts";
import { fromBridge, messageExtras, parseBridge, parseSendStatuses, saysDirect } from "../src/rules/bridges.ts";
import { allowNotification, conversationState, INBOX_DONE_EVENT_TYPE, LABELS_EVENT_TYPE, MUTE_EVENT_TYPE } from "../src/rules/marks.ts";
import { contactAddress, contactNamesKey, openContactNames, phoneNumber } from "../src/rules/contacts.ts";
import { messageActions, parseRoomFeatures } from "../src/rules/features.ts";
import { effectiveServerInput, isBeeper, namesServer, serverNameFromMxid, typedMxid } from "../src/rules/servers.ts";

const bytes = (text) => new Uint8Array(Buffer.from(text, "base64"));

function roomFeature({ content, query, ageMillis, edited, key, kind, mimeType, size }) {
  const features = parseRoomFeatures(content);
  if (query === "present") return features !== null;
  if (query === "canEdit") return features.canEdit(ageMillis, edited);
  if (query === "canDelete") return features.canDelete(ageMillis);
  if (query === "reactionKey") return features.reactionKey(key);
  if (query === "attachmentKind") return features.attachmentKind(mimeType);
  if (query === "checkFile") return features.checkFile(kind, mimeType, size);
  return features[query];
}

function recording(answers) {
  const requests = [];
  const post = async (path, body) => {
    requests.push({ path, body });
    return answers.shift();
  };
  return { requests, post };
}

export default {
  roomFeature,
  messageActions: ({ features, message }) => messageActions(message, parseRoomFeatures(features)),
  phoneNumber: ({ typed }) => phoneNumber(typed),
  contactAddress: ({ userId }) => contactAddress(userId),
  contactNamesKey: async ({ backupKey }) => Buffer.from(await contactNamesKey(bytes(backupKey))).toString("base64").replace(/=+$/, ""),
  openContactNames: ({ backupKey, userId, content }) => openContactNames(bytes(backupKey), userId, content),
  isBeeper: ({ server }) => isBeeper(server),
  serverNameFromMxid: ({ value }) => serverNameFromMxid(value),
  namesServer: ({ value }) => namesServer(value),
  typedMxid: ({ value }) => typedMxid(value),
  effectiveServerInput: ({ homeserver, user }) => effectiveServerInput(homeserver, user),
  beeperSendCode: async ({ email, answers }) => {
    const { requests, post } = recording([...answers]);
    const result = await sendCode(email, post);
    return { result: result.request ?? result, requests };
  },
  beeperAnswer: async ({ request, code, status, body }) => {
    const { requests, post } = recording([{ status, body }]);
    return { result: await answerCode(request, code, post), requests };
  },
  parseBridge: ({ content, sender }) => parseBridge(content, sender),
  saysDirect: ({ botId, fromBot, userId, beeper }) => saysDirect({ botId, fromBot }, userId, beeper),
  fromBridge: ({ sender, botId }) => fromBridge(sender, botId),
  parseSendStatuses: ({ events, botId }) => parseSendStatuses(events, botId),
  messageExtras: ({ event, fromBridge: bridged }) => messageExtras(event.content, bridged),
  allowNotification: ({ response, roomId, mention, now }) => {
    const { global = [], rooms = {} } = response.extensions.account_data;
    const events = rooms[roomId] ?? [];
    const content = (list, type) => list.findLast((event) => event.type === type)?.content;
    return allowNotification({
      tags: Object.keys(content(events, "m.tag")?.tags ?? {}),
      labelSettings: content(global, LABELS_EVENT_TYPE),
      mute: content(events, MUTE_EVENT_TYPE),
      mention,
      now,
    });
  },
  conversationState: ({ response, roomId, lastTimestampMillis, beeper, pinned }) => {
    const { global = [], rooms = {} } = response.extensions.account_data;
    const events = rooms[roomId] ?? [];
    const content = (list, type) => list.findLast((event) => event.type === type)?.content;
    const tags = Object.keys(content(events, "m.tag")?.tags ?? {}).filter((tag) => tag !== "m.favourite");
    return conversationState({
      tags: pinned ? [...tags, "m.favourite"] : tags,
      labelSettings: content(global, LABELS_EVENT_TYPE),
      done: beeper ? content(events, INBOX_DONE_EVENT_TYPE) : undefined,
      lastTimestampMillis,
    });
  },
};
