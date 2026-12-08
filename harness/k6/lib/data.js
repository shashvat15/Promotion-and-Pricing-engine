// Deterministic test data shared by every k6 script: a mock menu, a 500-rule set and 30-line carts.
// Seeded PRNG (mulberry32), so every run and every script sees the same menu and rules.

export function rng(seed) {
  let a = seed >>> 0;
  return function () {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

const int = (r, lo, hi) => lo + Math.floor(r() * (hi - lo + 1));
const pick = (r, list) => list[Math.floor(r() * list.length)];

// Mock menu: 1,000 SKUs in 50 categories, prices 20.00 to 600.00 INR in paise.
export const MENU = (() => {
  const r = rng(7);
  const items = [];
  for (let i = 0; i < 1000; i++) {
    items.push({ sku: `sku-${String(i).padStart(4, '0')}`, category: `cat-${String(i % 50).padStart(2, '0')}`,
                 unitPriceMinor: int(r, 40, 1200) * 50 });
  }
  return items;
})();

const skusOf = (category) => MENU.filter((m) => m.category === category);

function scope(r) {
  if (r() < 0.8) {
    const n = int(r, 1, 3);
    const skus = [];
    for (let k = 0; k < n; k++) skus.push(pick(r, MENU).sku);
    return { skus: [...new Set(skus)], categories: [] };
  }
  return { skus: [], categories: [pick(r, MENU).category] };
}

// 500 rules: about 55% percent, 15% fixed, 10% buy-X-get-Y, 10% bundle, 5% order threshold, 5% percent with
// a condition or limit. 40% of item rules sit in one of 40 exclusivity groups.
export function ruleSet(prefix) {
  const r = rng(42);
  const rules = [];
  for (let i = 0; i < 500; i++) {
    const id = `${prefix}-${String(i).padStart(3, '0')}`;
    const roll = r();
    const group = r() < 0.4 ? `G${int(r, 0, 39)}` : null;
    const priority = int(r, 0, 100);
    let rule;
    if (roll < 0.55) {
      rule = { level: 'ITEM', scope: scope(r), benefit: { type: 'PERCENT_OFF', basisPoints: int(r, 5, 40) * 100 } };
    } else if (roll < 0.70) {
      rule = { level: 'ITEM', scope: scope(r), benefit: { type: 'FIXED_OFF', amountMinor: int(r, 5, 100) * 100 } };
    } else if (roll < 0.80) {
      const cat = pick(r, MENU).category;
      rule = { level: 'ITEM', benefit: { type: 'BUY_X_GET_Y',
        buy: { scope: { categories: [cat] }, count: int(r, 1, 2) },
        get: { scope: { categories: [r() < 0.5 ? cat : pick(r, MENU).category] }, count: 1 } } };
    } else if (roll < 0.90) {
      const a = pick(r, MENU);
      const b = pick(r, skusOf(a.category).filter((m) => m.sku !== a.sku));
      rule = { level: 'ITEM', benefit: { type: 'BUNDLE_PRICE',
        bundlePriceMinor: Math.floor((a.unitPriceMinor + b.unitPriceMinor) * (0.7 + r() * 0.2)),
        items: [{ scope: { skus: [a.sku] }, count: 1 }, { scope: { skus: [b.sku] }, count: 1 }] } };
    } else if (roll < 0.95) {
      // Every order rule sits in one of 5 groups, so at most 5 stack (an ungrouped order rule stacks freely, D9).
      const t = { type: 'ORDER_THRESHOLD', minGrossMinor: int(r, 20, 200) * 1000 };
      if (r() < 0.5) t.basisPoints = int(r, 1, 4) * 100; else t.amountMinor = int(r, 5, 30) * 100;
      rule = { level: 'ORDER', benefit: t, orderGroup: `OG${int(r, 0, 4)}` };
    } else {
      rule = { level: 'ITEM', scope: scope(r), benefit: { type: 'PERCENT_OFF', basisPoints: int(r, 10, 50) * 100 } };
      if (r() < 0.5) {
        rule.conditions = [{ type: 'NTH_VISIT_IN_MONTH', n: int(r, 1, 3) }];
      } else {
        rule.limitKey = `lim-${i}`;
        rule.limit = { type: 'ONCE_PER_CUSTOMER_PER_DAYS', days: 30 };
      }
    }
    const isOrder = rule.level === 'ORDER';
    const exclusivityGroup = isOrder ? rule.orderGroup : group;   // groups never mix ITEM and ORDER (D20)
    delete rule.orderGroup;
    rules.push({ id, priority, exclusivityGroup, ...rule });
  }
  return { rules };
}

// A 30-line cart of distinct SKUs, quantity 1-3, for one of 10,000 customers.
export function cart(r, lines = 30) {
  const chosen = new Set();
  while (chosen.size < lines) chosen.add(int(r, 0, MENU.length - 1));
  return {
    customerId: `cust-${int(r, 0, 9999)}`,
    branchId: `branch-${int(r, 1, 50)}`,
    currency: 'INR',
    lines: [...chosen].map((i) => ({ ...MENU[i], quantity: int(r, 1, 3) })),
  };
}
