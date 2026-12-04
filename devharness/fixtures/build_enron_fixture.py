"""Builds the replay fixture for the Enron acceptance run (TEST DOUBLE for the language model).

Model responses cite evidence by content key ([K:fortune]); keys are resolved to the dossier's real
claim IDs after the research stage, so the fixture stays correct if claim numbering changes.
Usage: python3 build_enron_fixture.py <dossier.json|-> <out.json>
"""
import json, re, sys
KEYS = {
 "merger": "formed in 1985", "lay_ceo": "became chairman and chief executive", "hq": "headquarters in Houston",
 "m2m_1992": "approved Enron's request", "m2m_def": "estimated future value", "m2m_changes": "Later changes",
 "skilling_join": "joined Enron in 1990", "skilling_coo": "president and chief operating officer", "skilling_ceo": "chief executive officer in February 2001",
 "fastow_cfo": "chief financial officer in 1998", "ljm": "LJM1 and LJM2", "fastow_30m": "more than $30 million", "powers_designed": "designed to make Enron",
 "rev_rise": "rose from $13.3 billion", "rev_years": "$20.3 billion in 1997", "rev_trading": "full value of many trades",
 "fortune": "Most Innovative Company", "peak": "all-time high of $90.75", "mclean": "Is Enron Overpriced",
 "raptors": "called the Raptors", "raptors_stock": "capitalized largely", "raptors_fail": "could no longer absorb",
 "skilling_resign": "resigned as chief executive on August 14", "lay_return": "returned as chief executive", "watkins": "incredibly nervous",
 "loss": "third-quarter loss", "equity": "reduction in shareholder equity", "sec_inquiry": "opened an inquiry", "fastow_out": "replaced as chief financial officer",
 "restate": "reducing reported net income", "dynegy": "Dynegy", "below1": "below $1", "bankrupt": "filed for Chapter 11", "largest": "$63.4 billion in assets",
 "employees": "about 20,000 employees", "401k": "401(k) retirement plan", "62pct": "62 percent", "savings": "lost most of their retirement",
 "shred": "destroyed Enron-related documents", "andersen_conv": "convicted Arthur Andersen", "licenses": "surrendered its licenses", "overturn": "overturned the conviction",
 "ferc": "Federal Energy Regulatory Commission released", "deathstar": "Death Star", "sox": "Sarbanes-Oxley", "sox_cert": "certify their companies", "pcaob": "Accounting Oversight Board",
 "fastow_plea": "pleaded guilty", "fastow_sent": "six years in prison", "verdict": "convicted Kenneth Lay and Jeffrey Skilling", "counts19": "19 counts", "lay6": "all six counts",
 "alleged": "Prosecutors alleged", "lay_died": "died on July 5", "skilling24": "24 years", "honest": "honest-services", "skilling14": "reduced to 14 years", "released": "released from federal custody",
}
TOPIC = """SUBJECT: The collapse of Enron Corporation, the Houston energy-trading company that went bankrupt in December 2001
COMPANIES: Enron, Arthur Andersen, Dynegy, Fortune
TICKERS: none
PEOPLE: Kenneth Lay, Jeffrey Skilling, Andrew Fastow, Sherron Watkins, Bethany McLean
YEARS: 1985, 1992, 2000, 2001, 2002, 2006
QUERIES: Enron bankruptcy 2001 | Enron mark-to-market accounting | Enron LJM partnerships Fastow | Arthur Andersen obstruction conviction | Skilling Lay trial 2006
ANGLES: How the most admired company in America vanished in seven weeks | The accounting rule that let Enron book the future | Who was paid while employees lost everything"""
fx = {"topic_analysis": TOPIC}
fx["angles"] = """ANGLE: Booked in Advance: How Enron Vanished in Seven Weeks
QUESTION: How did a company Fortune called America's most innovative for six straight years collapse into bankruptcy in less than seven weeks?
CONFLICT: The numbers Enron reported versus the economic reality inside its contracts and partnerships
STAKES: $63.4 billion in assets, about 20,000 jobs and the retirement savings of employees who held Enron stock
SURPRISE: Fortune named Enron America's most innovative company in the same year it went bankrupt
REVELATION: Much of Enron's success was recorded in advance, and its losses were hedged with its own stock — so when the share price fell, the whole structure fell with it
EVIDENCE: {m2m_1992, m2m_def, m2m_changes, ljm, fastow_30m, powers_designed, rev_rise, rev_trading, peak, raptors, raptors_stock, raptors_fail, loss, equity, restate, bankrupt, largest, 62pct}
SCORE: 9

ANGLE: The Memo
QUESTION: What did Sherron Watkins see in August 2001 that investors did not?
CONFLICT: An insider's warning against a company's public confidence
STAKES: The careers and savings of thousands of employees
SURPRISE: The warning reached the chairman four months before bankruptcy
REVELATION: The warning described exactly what happened next
EVIDENCE: {watkins, lay_return, bankrupt}
SCORE: 7

ANGLE: The Trial
QUESTION: Who was held responsible for Enron's collapse?
CONFLICT: Prosecutors against Enron's former leaders
STAKES: Decades in prison
SURPRISE: Arthur Andersen's conviction was later overturned
REVELATION: The legal aftermath reshaped corporate accountability
EVIDENCE: {andersen_conv, overturn, verdict, skilling24}
SCORE: 6"""

fx["hook:UNEXPECTED_REVELATION"] = """HOOK: On October 16, 2001, a company that had just reported $100.8 billion in annual revenue announced a quarterly loss of $618 million. Less than seven weeks later, it was bankrupt. Its stock, once worth $90.75 a share, was trading below a dollar. This is not the story of a company that failed slowly. It is the story of a company whose success was partly written in advance, and of what happened when the future stopped cooperating."""
fx["hook:FINANCIAL_SHOCK"] = """HOOK: $63.4 billion in assets. About twenty thousand employees. And on December 2, 2001, a bankruptcy filing in New York, the largest in American history at that time. Enron did not run out of customers or products. It ran out of something much harder to measure. To understand how, you have to go back to an accounting decision made almost a decade earlier."""
fx["hook:CONTRADICTION"] = """HOOK: For six years in a row, Fortune magazine named Enron America's most innovative company. In the sixth of those years, Enron filed for bankruptcy. Both things are true. The innovation was real, and so was the problem hiding inside it. The question is how a company could be celebrated and collapsing at the same time, and why so few people could tell the difference."""
fx["hook:MYSTERY"] = """HOOK: In August 2001, an Enron vice president wrote to her chairman that she was incredibly nervous the company would implode in a wave of accounting scandals. Four months later, it did. What did she see that investors, analysts and auditors did not? And why did the warning arrive only at the very end, when almost nothing could be saved?"""
fx["hook:HISTORICAL_IRONY"] = """HOOK: In 1992, regulators approved an accounting method that let Enron count the future value of a contract on the day it was signed. It looked like a technicality. Almost a decade later, that technicality sat at the center of the largest corporate collapse America had ever seen. This is how a rule meant to describe the future became a machine for believing in it."""
fx["hook_judge"] = """HOOK: 1
CURIOSITY: 9
CLARITY: 9
ORIGINALITY: 8
EMOTION: 8
RELEVANCE: 9
CONNECTION: 10

HOOK: 2
CURIOSITY: 8
CLARITY: 8
ORIGINALITY: 7
EMOTION: 8
RELEVANCE: 8
CONNECTION: 8

HOOK: 3
CURIOSITY: 8
CLARITY: 9
ORIGINALITY: 7
EMOTION: 7
RELEVANCE: 9
CONNECTION: 8

HOOK: 4
CURIOSITY: 9
CLARITY: 8
ORIGINALITY: 8
EMOTION: 9
RELEVANCE: 7
CONNECTION: 6

HOOK: 5
CURIOSITY: 8
CLARITY: 8
ORIGINALITY: 9
EMOTION: 6
RELEVANCE: 9
CONNECTION: 9"""

fx["outline"] = """CHAPTER: 1
TITLE: The Most Admired Company
PURPOSE: Establish what Enron was and why the world believed in it
BEATS: 1985 merger and Houston headquarters; Skilling's idea of trading gas like a financial product; revenue climbing from $13.3 billion to $100.8 billion; Fortune's six straight innovation awards; the open question of how the money was made
EVIDENCE: {merger, lay_ceo, hq, skilling_join, rev_rise, rev_years, fortune}
MOOD: DISCOVERY
WORDS: 280

CHAPTER: 2
TITLE: Booking the Future
PURPOSE: Explain mark-to-market accounting simply and why it mattered
BEATS: the 1992 approval; what booking future value means; estimates flowing into earnings; trading counted at full value as revenue
EVIDENCE: {m2m_1992, m2m_def, m2m_changes, rev_trading}
MOOD: NEUTRAL
WORDS: 280

CHAPTER: 3
TITLE: The Partnerships
PURPOSE: Introduce Fastow and the off-balance-sheet structures
BEATS: Fastow becomes CFO; LJM1 and LJM2; more than $30 million to Fastow; deals designed to improve the statements; the Raptors backed by Enron's own stock
EVIDENCE: {fastow_cfo, ljm, fastow_30m, powers_designed, raptors, raptors_stock, raptors_fail}
MOOD: TENSION
WORDS: 290

CHAPTER: 4
TITLE: The Summit
PURPOSE: Show the peak and the first public doubts
BEATS: $90.75 share price; Skilling becomes CEO; Fortune asks whether Enron is overpriced; the California trading memos revealed later
EVIDENCE: {peak, skilling_ceo, mclean, ferc, deathstar}
MOOD: DISCOVERY
WORDS: 270

CHAPTER: 5
TITLE: Six Months
PURPOSE: The sudden resignation and the warning
BEATS: Skilling resigns after about six months; Lay returns; Watkins's memo
EVIDENCE: {skilling_resign, lay_return, watkins}
MOOD: TENSION
WORDS: 250

CHAPTER: 6
TITLE: Seven Weeks
PURPOSE: The collapse, day by day
BEATS: the $618 million loss and $1.2 billion equity reduction; SEC inquiry; Fastow replaced; restatement of $586 million; Dynegy walks away; shares below $1
EVIDENCE: {loss, equity, sec_inquiry, fastow_out, restate, dynegy, below1, raptors_fail}
MOOD: REVEAL
WORDS: 320

CHAPTER: 7
TITLE: December 2
PURPOSE: The human cost
BEATS: the bankruptcy and its scale; twenty thousand employees; 401(k) concentration; lost savings; the auditor's shredding
EVIDENCE: {bankrupt, largest, employees, 401k, 62pct, savings, shred}
MOOD: SOMBER
WORDS: 270

CHAPTER: 8
TITLE: The Reckoning
PURPOSE: Accountability in court and in law
BEATS: Andersen convicted then overturned; Sarbanes-Oxley; Fastow's plea; Lay and Skilling convicted; Lay's death; Skilling's sentence and release
EVIDENCE: {andersen_conv, licenses, overturn, sox, sox_cert, pcaob, fastow_plea, fastow_sent, verdict, counts19, lay6, alleged, lay_died, skilling24, honest, skilling14, released}
MOOD: REVEAL
WORDS: 320

CHAPTER: 9
TITLE: Written in Advance
PURPOSE: Answer the central question and close
BEATS: how booked-in-advance profits and self-backed hedges made the collapse fast; why confidence was the real asset; what changed after Enron
EVIDENCE: {m2m_def, raptors_stock, raptors_fail, sox_cert, pcaob}
MOOD: RESOLVE
WORDS: 270"""

ch = {}
ch[1] = """Enron began in 1985 as a merger of two pipeline companies: Houston Natural Gas and InterNorth, a natural gas business from Omaha, Nebraska [K:merger]. Kenneth Lay, who had run Houston Natural Gas, became chairman and chief executive of the combined company [K:lay_ceo]. Enron put its headquarters in Houston, Texas [K:hq].

For a few years, it was what it looked like: a company that moved gas through pipes. Then, in 1990, Jeffrey Skilling arrived with a different idea [K:skilling_join]. Gas, he argued, did not have to be just a commodity sitting in a pipeline. It could be traded like a financial product, with contracts, prices and risk that changed hands every day.

The idea worked, at least on paper. Enron's reported revenue rose from $13.3 billion in 1996 to $20.3 billion in 1997 [K:rev_rise, K:rev_years]. It reached $31.3 billion in 1998, and $40.1 billion in 1999 [K:rev_years]. Then, in 2000, it jumped to $100.8 billion [K:rev_rise].

The business press took notice. Fortune magazine named Enron America's most innovative company six years running, from 1996 to 2001 [K:fortune]. Employees were proud to work there. Investors were proud to own it.

Those figures made Enron, on paper, one of the largest companies in the United States. A business that had started with pipelines now presented itself as something closer to a market: a place where energy, and eventually many other things, could be bought, sold and priced.

But a company that grows this fast invites a simple question. Where, exactly, is the money coming from? The answer begins not on a trading floor, but in an accounting rule approved years earlier."""
ch[2] = """In 1992, the SEC approved Enron's request to use a method called mark-to-market accounting for its natural gas trading contracts [K:m2m_1992].

Here is what that means. Imagine you sign a contract today to supply gas for the next ten years. Under traditional accounting, you record the income as the gas is delivered, year after year. Under mark-to-market accounting, Enron could estimate the future value of that long-term contract and record it as income in the period the contract was signed [K:m2m_def].

In other words, a decade of expected profit could appear in this quarter's results. And because the value was an estimate, it could change. Later changes in those estimates also flowed into reported earnings [K:m2m_changes].

Mark-to-market accounting is not a crime. Financial firms use it every day for assets with clear market prices. The difficulty begins when there is no clear market, when the price of a contract depends on assumptions about the future. Then the number on the page is only as honest as the assumptions behind it.

There was a second feature of Enron's reporting. Much of its revenue came from trading, and for many trades, Enron counted the full value of the transaction as revenue [K:rev_trading]. That helps explain how revenue could climb so dramatically in such a short time.

So by the late 1990s, Enron had two powerful tools: income it could book in advance, and revenue figures that grew with every trade. What it needed next was a way to manage the risks those numbers carried. That is where the partnerships came in."""
ch[3] = """In 1998, Andrew Fastow became Enron's chief financial officer [K:fastow_cfo]. He was the person responsible for the company's money. He also built something unusual.

Fastow created and managed partnerships known as LJM1 and LJM2, and those partnerships did business with Enron while he was its chief financial officer [K:ljm]. Put simply, the man responsible for Enron's finances was also running entities on the other side of Enron's deals.

When the board later commissioned an internal investigation, its findings were blunt. The Powers Report found that Fastow received more than $30 million from the LJM partnerships [K:fastow_30m]. It concluded that many transactions with these partnerships were designed to make Enron's financial statements look better, rather than to achieve real economic objectives [K:powers_designed].

The most important structures had a name that sounded like a predator: the Raptors. According to the Powers Report, Enron used these special purpose entities to hedge losses on its investments [K:raptors]. A hedge is supposed to work like insurance. If one investment falls, the hedge pays out.

But insurance is only as strong as the company that provides it. And the Raptors were capitalized largely with Enron's own stock [K:raptors_stock]. Enron was, in effect, insuring itself with its own share price.

That arrangement has a hidden flaw. It works only as long as the stock stays high. When Enron's share price fell, the Raptors could no longer absorb the losses they were meant to cover [K:raptors_fail].

For now, though, the stock was not falling. It was about to reach its highest point ever."""
ch[4] = """In August 2000, Enron's stock reached an all-time high of $90.75 per share [K:peak]. Things were going very well. The company was very successful and very admired.

In February 2001, Jeffrey Skilling became chief executive officer [K:skilling_ceo]. He was now in charge of the whole company. Many people thought this was very good news.

In March 2001, Fortune published an article by Bethany McLean called "Is Enron Overpriced?" [K:mclean]. The article asked how Enron made its money. This was an important question.

Later, in May 2002, the Federal Energy Regulatory Commission released internal Enron memos about trading during the California energy crisis [K:ferc]. The strategies had names such as Death Star and Get Shorty [K:deathstar].

So the company was at its peak, but some people were starting to ask questions. Things were about to change."""
ch[5] = """On August 14, 2001, Jeffrey Skilling resigned as chief executive, after about six months in the job, citing personal reasons [K:skilling_resign]. Kenneth Lay returned to run the company [K:lay_return].

From the outside, it was a puzzle. A chief executive does not usually leave half a year after reaching the top, in the middle of a period the company described as a success. Inside Enron, at least one employee was already worried about what the numbers concealed.

That same August, Enron vice president Sherron Watkins wrote a memo to Kenneth Lay. One line from it would become the most quoted sentence of the entire affair: "I am incredibly nervous that we will implode in a wave of accounting scandals." [K:watkins]

Read that line again, and notice what it does not say. It does not say that the business was failing. It does not say that customers were leaving. Watkins was worried about accounting, about the distance between what Enron reported and what Enron actually had.

Her memo arrived at a moment when the structures we have already met depended on one thing more than any other: the share price. The partnerships, the Raptors, the hedges backed by Enron's own stock, all of it worked as long as investors kept their confidence.

In the autumn of 2001, that confidence was about to be tested in public. And unlike a forecast in a contract, a public announcement cannot be marked to market. Once it is made, it cannot be taken back."""
ch[6] = """On October 16, 2001, Enron reported a third-quarter loss of $618 million [K:loss]. In the same announcement, it disclosed a $1.2 billion reduction in shareholder equity, partly related to the partnerships run by Andrew Fastow [K:equity].

For investors, that second number was the shock. A loss can be explained. A sudden hole in shareholder equity, linked to the chief financial officer's own partnerships, raises a different question: what else is there?

Six days later, on October 22, Enron disclosed that the SEC had opened an inquiry into its transactions with the partnerships [K:sec_inquiry]. Two days after that, on October 24, Fastow was replaced as chief financial officer [K:fastow_out].

Now the hidden flaw in the Raptors became visible. As Enron's share price fell, the structures backed by Enron's own stock could no longer absorb the losses they were designed to cover [K:raptors_fail]. Every drop in the stock made the problem worse, and every new disclosure pushed the stock lower.

On November 8, Enron restated its financial results for 1997 through 2000, reducing reported net income by $586 million [K:restate]. Years of results that investors had trusted were now officially different.

There was still one possible rescue. A smaller rival, Dynegy, had agreed to merge with Enron. On November 28, that deal was cancelled, after credit rating agencies cut Enron's debt to junk status [K:dynegy].

By the end of November, Enron shares were trading below $1 [K:below1]. Fifteen months earlier, they had been worth $90.75 [K:peak]. The company that booked the future in advance had run out of future to book."""
ch[7] = """On December 2, 2001, Enron filed for Chapter 11 bankruptcy protection in New York [K:bankrupt]. With $63.4 billion in assets, it was the largest corporate bankruptcy in American history at that time [K:largest].

Behind that number were people. Enron had about twenty thousand employees [K:employees]. Many of them held Enron stock in their 401(k) retirement plan [K:401k]. At the end of 2000, about 62 percent of the plan's assets were invested in Enron stock [K:62pct].

That concentration turned a corporate collapse into a personal one. When the stock collapsed, many employees lost most of their retirement savings [K:savings]. People who had trusted the company with their careers had also trusted it with their futures, and both disappeared in the same few weeks.

There was one more institution caught in the fall. Arthur Andersen, Enron's auditor, was supposed to be an independent check on the company's numbers. In October and November 2001, as the crisis unfolded, Arthur Andersen destroyed Enron-related documents [K:shred].

An auditor exists to give outsiders a reason to believe the figures. At Enron, the figures had depended on estimates, on partnerships and on confidence. Now the confidence was gone, the partnerships had failed, and the auditor was destroying paper.

For the employees, there was no hedge. The company's own structures had been built to protect reported earnings, not the people whose savings were tied to its stock. The Raptors had been capitalized with Enron shares [K:raptors_stock]. So, in a very different way, had the retirement accounts of many of its workers [K:401k].

The bankruptcy ended Enron as a business. It did not end the story. The questions that remained were no longer about accounting. They were about responsibility, and they would take years to answer."""
ch[8] = """The first verdict came quickly. In June 2002, a federal jury in Houston convicted Arthur Andersen of obstruction of justice [K:andersen_conv]. In August 2002, the firm surrendered its licenses to practice as certified public accountants [K:licenses]. Then came an ironic twist. In 2005, the U.S. Supreme Court overturned that conviction, because the jury instructions were flawed [K:overturn]. By then, the firm could not be brought back.

Washington responded with new law. In July 2002, President George W. Bush signed the Sarbanes-Oxley Act [K:sox]. It requires chief executives and chief financial officers to certify their companies' financial reports [K:sox_cert]. It also created the Public Company Accounting Oversight Board to supervise auditors [K:pcaob].

The criminal cases moved more slowly. In January 2004, Andrew Fastow pleaded guilty to two counts of conspiracy [K:fastow_plea]. In September 2006, he was sentenced to six years in prison [K:fastow_sent].

On May 25, 2006, a federal jury in Houston convicted Kenneth Lay and Jeffrey Skilling [K:verdict]. Prosecutors alleged that the executives had lied to investors about the company's financial condition [K:alleged]. Skilling was convicted on 19 counts, including conspiracy, securities fraud and insider trading [K:counts19]. Lay was convicted on all six counts against him [K:lay6].

Lay never heard his sentence. He died on July 5, 2006, and his conviction was later vacated [K:lay_died]. In October 2006, Skilling was sentenced to 24 years in prison [K:skilling24]. In 2010, the Supreme Court narrowed the honest-services fraud law in his case [K:honest]. In 2013, his sentence was reduced to 14 years [K:skilling14], and he was released from federal custody in 2019 [K:released]."""
ch[9] = """So how did a company Fortune called America's most innovative for six straight years collapse into bankruptcy in less than seven weeks?

Part of the answer was written into its accounting. Under mark-to-market accounting, Enron could record the estimated future value of a long-term contract as income in the period it was signed [K:m2m_def]. Profits that depended on the future were reported in the present. When the future looked bright, that made Enron look extraordinary.

The other part was written into its hedges. The Raptors were capitalized largely with Enron's own stock [K:raptors_stock]. They protected the company only while the share price stayed high. When the price fell, they failed at exactly the moment they were needed [K:raptors_fail].

Put those two pieces together and the speed of the collapse makes sense. Enron's most valuable asset was not a pipeline or a trading desk. It was confidence: the belief of investors, lenders and employees that the numbers meant what they said. Once that belief cracked in October 2001, every structure built on it cracked too.

There is a lesson in the timing, too. The warnings were not invisible. A magazine asked in March 2001 whether the stock was overpriced [K:mclean]. A vice president wrote in August that she feared an implosion [K:watkins]. But warnings are words, and Enron's reported numbers were still enormous. It took the company's own announcement of a $1.2 billion reduction in shareholder equity to turn doubt into panic [K:equity].

What changed afterwards was, above all, a rule about responsibility. Chief executives and chief financial officers must now certify their companies' financial reports [K:sox_cert], and auditors answer to a dedicated oversight board [K:pcaob].

Enron's story is often told as a story of greed. It is also a story about time. A company that books tomorrow's profits today must keep tomorrow arriving on schedule. At Enron, it stopped arriving, and the company that had written its success in advance found that the ending had been written too."""
for i,t in ch.items(): fx[f"chapter:{i}"] = t

fx["review:1"] = """CHAPTER: 1
SCORE: 8
PROBLEM: Strong setup; the Fortune citation should point to the right evidence.
FIX: none

CHAPTER: 2
SCORE: 9
PROBLEM: Clear explanation of a technical idea.
FIX: none

CHAPTER: 3
SCORE: 9
PROBLEM: Good escalation.
FIX: none

CHAPTER: 4
SCORE: 4
PROBLEM: Flat and generic: repeated "very", no tension, weak transitions, and the California memos are introduced without context.
FIX: Rebuild the chapter around the contrast between the peak share price and the first public doubt; put the California memos in context as something revealed later; end with a strong transition into Skilling's resignation.

CHAPTER: 5
SCORE: 8
PROBLEM: Good.
FIX: none

CHAPTER: 6
SCORE: 9
PROBLEM: Strong pacing.
FIX: none

CHAPTER: 7
SCORE: 8
PROBLEM: Good.
FIX: none

CHAPTER: 8
SCORE: 8
PROBLEM: Dense with dates but clear.
FIX: none

CHAPTER: 9
SCORE: 9
PROBLEM: Answers the central question.
FIX: none
RESOLVED: YES"""
fx["rewrite:1:4"] = """In August 2000, Enron's stock reached an all-time high of $90.75 per share [K:peak]. At that price, the market was not just valuing a gas company. It was paying for a story about the future, the same future that mark-to-market accounting allowed Enron to book in advance.

In February 2001, Jeffrey Skilling, the architect of that story, became chief executive officer [K:skilling_ceo]. It should have been his moment of triumph.

Instead, within weeks, a crack appeared in public. On March 5, 2001, Fortune published an article by Bethany McLean titled "Is Enron Overpriced?" [K:mclean]. The question was deceptively simple. The article asked how Enron actually made its money, and the company's answers did not fully settle it.

There was more happening on Enron's trading desks than outsiders knew. Only later, in May 2002, did the Federal Energy Regulatory Commission release internal Enron memos describing trading strategies used during the California energy crisis of 2000 and 2001 [K:ferc]. The strategies had names such as "Death Star" and "Get Shorty" [K:deathstar]. Those names would not become public until the company was already gone.

In the spring of 2001, Enron still looked untouchable. The stock was off its peak, but the company's reputation was intact, and its new chief executive was the man who had designed its strategy.

He would last about six months."""
fx["review:2"] = """CHAPTER: 1
SCORE: 8
PROBLEM: Good.
FIX: none

CHAPTER: 4
SCORE: 8
PROBLEM: Now builds tension and transitions well.
FIX: none

CHAPTER: 9
SCORE: 9
PROBLEM: Clear resolution.
FIX: none
RESOLVED: YES"""
fx["packaging"] = """TITLE1: Enron: The Company That Booked Its Future in Advance
TITLE2: How America's Most Innovative Company Vanished in Seven Weeks
TITLE3: The Accounting Rule Behind the Enron Collapse
TITLE4: Enron's Final Seven Weeks
TITLE5: Inside the Raptors: How Enron Insured Itself With Its Own Stock
THUMBNAIL_TEXT: BOOKED IN ADVANCE
DESCRIPTION: In 2000, Enron reported $100.8 billion in revenue. Less than seven weeks after announcing a $618 million loss in October 2001, it was bankrupt. This documentary explains how mark-to-market accounting and partnerships backed by Enron's own stock turned confidence into the company's most fragile asset.
KEYWORDS: Enron, Enron collapse, mark-to-market accounting, Andrew Fastow, Jeffrey Skilling, Kenneth Lay, Arthur Andersen, Sarbanes-Oxley, corporate fraud documentary, business history"""

def resolve(fx, dossier):
    ids = {}
    if dossier:
        for k, sub in KEYS.items():
            hits = [c["id"] for c in dossier["claims"] if sub in c["text"]]
            if not hits: raise SystemExit(f"key {k} ({sub!r}) matches no claim")
            ids[k] = hits[0]
    rep = lambda m: "[" + ", ".join(ids.get(x.strip()[2:], "C0") for x in m.group(1).split(",")) + "]"
    rep_list = lambda m: "EVIDENCE: " + ", ".join(ids.get(k.strip(), "C0") for k in m.group(1).split(","))
    return {k: re.sub(r"EVIDENCE: \{([\w, ]+)\}", rep_list, re.sub(r"\[((?:K:\w+)(?:,\s*K:\w+)*)\]", rep, v)) for k, v in fx.items()}

dossier = None if len(sys.argv) < 2 or sys.argv[1] == "-" else json.load(open(sys.argv[1]))
json.dump(resolve(fx, dossier), open(sys.argv[2] if len(sys.argv) > 2 else "enron_fixture.json", "w"), indent=1, ensure_ascii=False)
print('chapter words', sum(len(t.split()) for k,t in fx.items() if k.startswith('chapter:')))
