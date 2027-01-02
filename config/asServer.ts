/** As in a document of `server/openapi`, as far as this reads it. */
interface Schema {
  $ref?: string;
  properties?: Record<string, Schema>;
  items?: Schema;
  anyOf?: Schema[];
  oneOf?: Schema[];
  allOf?: Schema[];
}
interface Operation {
  responses?: Record<string, { content?: Record<string, { schema?: Schema }> }>;
}
interface Document {
  paths: Record<string, unknown>;
  components: { schemas: Record<string, unknown> };
}

/**
 * An invented answer as the server would send it: with null for everything that the answer leaves out,
 * because that is how the server says that there is nothing. Without this, a page can pass all its
 * tests and then take the null for something.
 */
export async function asServer(document: Document, request: Request, answer: Response) {
  const called = new URL(request.url).pathname;
  const matches = (path: string) =>
    new RegExp(`^${path.replaceAll(/\{\w+\}/g, '[^/]+')}$`).test(called);
  // A path without a variable part comes before one that has it.
  const path = Object.keys(document.paths)
    .sort((a, b) => a.split('{').length - b.split('{').length)
    .find(matches);
  const operations = (path && document.paths[path]) as Record<string, Operation> | undefined;
  const content = operations?.[request.method.toLowerCase()]?.responses?.[answer.status]?.content;
  const schema = content?.['application/json']?.schema;
  if (!schema) {
    return answer;
  }
  const { status, headers } = answer;
  return Response.json(filled(document, schema, await answer.json()), { status, headers });
}

function filled(document: Document, schema: Schema, value: unknown): unknown {
  const { $ref, items, anyOf = [], oneOf = [], allOf = [] } = schema;
  if (value === null || typeof value !== 'object') {
    return value;
  }
  if ($ref) {
    const of = document.components.schemas[$ref.replace(/^.*\//, '')] as Schema;
    return filled(document, of, value);
  }
  if (Array.isArray(value)) {
    return items ? value.map((one) => filled(document, items, one)) : value;
  }
  const all = [...allOf, ...anyOf, ...oneOf].reduce<unknown>(
    (done, one) => filled(document, one, done),
    value,
  );
  const now: Record<string, unknown> = { ...(all as Record<string, unknown>) };
  for (const [name, of] of Object.entries(schema.properties ?? {})) {
    now[name] = filled(document, of, now[name] ?? null);
  }
  return now;
}
