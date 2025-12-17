package org.example.service;

import opennlp.tools.namefind.NameFinderME;
import opennlp.tools.namefind.TokenNameFinderModel;
import opennlp.tools.postag.POSModel;
import opennlp.tools.postag.POSTaggerME;
import opennlp.tools.chunker.ChunkerME;
import opennlp.tools.chunker.ChunkerModel;
import opennlp.tools.tokenize.TokenizerME;
import opennlp.tools.tokenize.TokenizerModel;
import opennlp.tools.util.Span;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class NLPService {
    private final TokenizerME tokenizer;
    private final NameFinderME personFinder; // optional
    private final NameFinderME dateFinder;   // optional
    private final NameFinderME timeFinder;   // optional
    private final POSTaggerME posTagger;     // optional
    private final ChunkerME chunker;         // optional

    public NLPService() {
        TokenizerME tk = null;
        NameFinderME pf = null;
        NameFinderME df = null;
        NameFinderME tf = null;
        POSTaggerME pt = null;
        ChunkerME ck = null;
        try (InputStream modelIn = new ClassPathResource("en-token.bin").getInputStream()) {
            TokenizerModel model = new TokenizerModel(modelIn);
            tk = new TokenizerME(model);
        } catch (IOException e) { }
        try (InputStream personIn = new ClassPathResource("en-ner-person.bin").getInputStream()) {
            TokenNameFinderModel pmodel = new TokenNameFinderModel(personIn);
            pf = new NameFinderME(pmodel);
        } catch (IOException e) { }
        try (InputStream dateIn = new ClassPathResource("en-ner-date.bin").getInputStream()) {
            TokenNameFinderModel dmodel = new TokenNameFinderModel(dateIn);
            df = new NameFinderME(dmodel);
        } catch (IOException e) { }
        try (InputStream timeIn = new ClassPathResource("en-ner-time.bin").getInputStream()) {
            TokenNameFinderModel tmodel = new TokenNameFinderModel(timeIn);
            tf = new NameFinderME(tmodel);
        } catch (IOException e) { }
        try (InputStream posIn = new ClassPathResource("en-pos-maxent.bin").getInputStream()) {
            POSModel p = new POSModel(posIn);
            pt = new POSTaggerME(p);
        } catch (IOException e) { }
        try (InputStream chIn = new ClassPathResource("en-chunker.bin").getInputStream()) {
            ChunkerModel cm = new ChunkerModel(chIn);
            ck = new ChunkerME(cm);
        } catch (IOException e) { }
        this.tokenizer = tk;
        this.personFinder = pf;
        this.dateFinder = df;
        this.timeFinder = tf;
        this.posTagger = pt;
        this.chunker = ck;
    }

    public Map<String, Object> parse(String text) {
        Map<String, Object> result = new HashMap<>();
        if (text == null || text.trim().isEmpty()) {
            result.put("intent", "help");
            result.put("entities", Collections.emptyMap());
            return result;
        }
        String q = text.toLowerCase(Locale.ROOT).trim();
        String[] tokens = tokenizer != null ? tokenizer.tokenize(q) : q.split("\\s+");
        Set<String> tset = new HashSet<>(Arrays.asList(tokens));

        // Scoring-based intent detection for flexibility
        Map<String, Integer> scores = new HashMap<>();
        scores.put("show", scoreIntent(tset, List.of("show","display","list","view","see","all","pending","approved","rejected")));
        int searchScore = scoreIntent(tset, List.of("search","find","filter","query"));
        scores.put("search", searchScore);
        int createScore = scoreIntent(tset, List.of("create","send","give","award","kudos","appreciation","ecard","recognition"));
        // boost create score if phrase contains "to <name>"
        if (q.matches(".*\\bto\\s+[a-z]+.*")) createScore += 1;
        scores.put("create", createScore);
        int approveScore = scoreIntent(tset, List.of("approve","accept","authorize","ok"));
        if (q.matches(".*\\b(\\d+)\\b.*")) approveScore += 1; // id present
        scores.put("approve", approveScore);
        int rejectScore = scoreIntent(tset, List.of("reject","decline","deny"));
        if (q.matches(".*\\b(\\d+)\\b.*")) rejectScore += 1; // id present
        scores.put("reject", rejectScore);

        // Strong precedence: explicit approve/reject keywords set the intent
        String intent;
        if (tset.contains("approve")) intent = "approve";
        else if (tset.contains("reject")) intent = "reject";
        else {
            // Choose intent with highest score; tie-breaker priority: create > show > search > approve > reject > help
            intent = scores.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("help");
            if (scores.getOrDefault(intent,0) == 0) intent = "help";
        }

        Map<String, String> entities = new HashMap<>();

        // Subject/object detection: employees vs recognitions
        boolean mentionsEmployees = tset.contains("employee") || tset.contains("employees") || q.contains("team members") || q.contains("colleagues")
                || q.matches(".*\\bteam\\s*lead(s)?\\b.*") || tset.contains("teamlead") || tset.contains("teamleads")
                || tset.contains("manager") || tset.contains("managers");
        boolean mentionsRecognitions = tset.contains("recognition") || tset.contains("recognitions") || tset.contains("award") || tset.contains("ecard") || tset.contains("kudos");
        if (mentionsEmployees) {
            int ei = indexOfAny(q, List.of("employees", "employee", "team members", "colleagues"));
            int ri = indexOfAny(q, List.of("recognitions", "recognition", "award", "ecard", "kudos"));
            boolean employeesFirst = ei >= 0 && (ri < 0 || ei <= ri);
            boolean directiveStart = q.matches("^\\s*(list|show|display|view|see|create|add|hire|new|update|edit|promote|demote|delete|remove|terminate|fire).{0,120}\\b(employees|employee)\\b.*");
            if (employeesFirst || directiveStart || !mentionsRecognitions) {
                entities.put("object", "employees");
            }
            // Action detection for employees
            if (tset.contains("create") || tset.contains("add") || tset.contains("hire") || tset.contains("new")) {
                entities.put("action", "create");
            } else if (tset.contains("update") || tset.contains("edit") || tset.contains("promote") || tset.contains("demote") || tset.contains("change") || tset.contains("set")) {
                entities.put("action", "update");
                // Role capture for promote/demote: "to <role>"
                Matcher roleM = Pattern.compile("\\bto\\s+(employee|team\\s*lead|teamlead|manager|admin)\\b", Pattern.CASE_INSENSITIVE).matcher(text);
                if (roleM.find()) {
                    String roleWord = roleM.group(1).toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
                    String roleNorm = switch (roleWord) {
                        case "teamlead", "teamleader" -> "teamlead";
                        case "manager" -> "manager";
                        case "admin" -> "admin";
                        default -> "employee";
                    };
                    entities.put("role", roleNorm);
                }
            } else if (tset.contains("delete") || tset.contains("remove") || tset.contains("terminate") || tset.contains("fire")) {
                entities.put("action", "delete");
            }
            // Try to capture an employee id if present
            Matcher empId = Pattern.compile("\\b(?:employee\\s*)?(?:id\\s*)?(\\d{1,10})\\b").matcher(q);
            if (empId.find()) {
                entities.put("id", empId.group(1));
            }
            // Special phrases for employees domain
            if (q.matches(".*\\bunder\\s+me\\b.*")) {
                entities.put("managerSelf", "true");
            }
            if (tset.contains("everyone") || q.contains("all the employees") || q.contains("all employees")) {
                entities.put("everyone", "true");
            }
            // Role filter: teamleads/managers
            if (q.matches(".*\\b(team\\s*leads|teamleads|team\\s*lead)\\b.*")) {
                entities.put("roleFilter", "teamlead");
            } else if (q.matches(".*\\b(managers|manager)\\b.*")) {
                entities.put("roleFilter", "manager");
            }
        }

        // Status
        if (tset.contains("pending")) entities.put("status", "PENDING");
        else if (tset.contains("approved")) entities.put("status", "APPROVED");
        else if (tset.contains("rejected")) entities.put("status", "REJECTED");

        // Me/self phrases
        if (q.contains("by me") || q.contains("from me") || q.contains("sent by me")) {
            entities.put("senderSelf", "true");
        }
        if (q.contains("to me") || q.contains("of me") || q.contains("for me")) {
            entities.put("recipientSelf", "true");
        }
        if (q.matches(".*\\bi(?:'ve| have)? sent\\b.*")) {
            entities.put("senderSelf", "true");
        }
        if (q.matches(".*\\bi(?:'ve| have)? received\\b.*")) {
            entities.put("recipientSelf", "true");
        }

        // Sender/recipient by email
        Pattern emailPattern = Pattern.compile("([a-z0-9_.%+-]+@[a-z0-9.-]+\\.[a-z]{2,})");
        Matcher m = emailPattern.matcher(q);
        if (m.find()) {
          String email = m.group(1);
          if (q.contains("from ")) entities.put("senderEmail", email);
          if (q.contains("of ") || q.contains("to ")) entities.put("recipientEmail", email);
        }

        // Person name extraction using NameFinder if available
        List<String> foundPersons = new ArrayList<>();
        if (personFinder != null) {
            String[] rawTokens = tokenizer != null ? tokenizer.tokenize(text) : text.split("\\s+");
            Span[] spans = personFinder.find(rawTokens);
            for (Span s : spans) {
                StringBuilder sb = new StringBuilder();
                for (int i = s.getStart(); i < s.getEnd(); i++) {
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(rawTokens[i]);
                }
                String name = sb.toString().trim();
                if (!name.isEmpty()) foundPersons.add(name);
            }
            personFinder.clearAdaptiveData();
        }

        // Sender/recipient by name (improved regex + fallback to NameFinder results)
        Pattern fromPattern = Pattern.compile("\\bfrom\\s+([a-zA-Z]+(?:\\s+[a-zA-Z]+){0,3})\\b");
        Matcher fm = fromPattern.matcher(q);
        if (fm.find()) {
            entities.put("senderName", titleCase(fm.group(1).trim()));
        }
        // Manager filter: 'under <name>'
        Pattern underPattern = Pattern.compile("\\bunder\\s+([a-zA-Z]+(?:\\s+[a-zA-Z]+){0,3})\\b");
        Matcher um = underPattern.matcher(q);
        if (um.find()) {
            entities.put("managerName", titleCase(um.group(1).trim()));
        }
        Pattern ofPattern = Pattern.compile("\\bof\\s+([a-zA-Z]+(?:\\s+[a-zA-Z]+){0,3})\\b");
        Matcher om = ofPattern.matcher(q);
        if (om.find()) {
            entities.put("recipientName", titleCase(om.group(1).trim()));
        }
        Pattern toPattern = Pattern.compile("\\bto\\s+([a-zA-Z\\s]+?)(?=\\s+(for|about|regarding|on)\\b|$)");
        Matcher tm = toPattern.matcher(q);
        if (tm.find()) {
            String cand = tm.group(1).trim().replaceAll("\\s+", " ");
            if (!cand.isEmpty()) entities.put("recipientName", titleCase(cand));
        }
        // If still no recipientName and NameFinder found a person, use the first
        if (!entities.containsKey("recipientName") && !foundPersons.isEmpty()) {
            entities.put("recipientName", foundPersons.get(0));
        }

        // Additional recipient pattern: 'for <name> for <...>'
        Pattern forNameThenFor = Pattern.compile("\\bfor\\s+([a-zA-Z]+(?:\\s+[a-zA-Z]+){0,3})\\b(?=\\s+for\\b)");
        Matcher fnf = forNameThenFor.matcher(q);
        if (fnf.find()) {
            entities.put("recipientName", titleCase(fnf.group(1).trim()));
        }

        // Recognition id: support 'id 123', 'recognition 123' and bare number for approve/reject intents
        Pattern idPattern = Pattern.compile("(?i)\\b(?:id\\s*|recognition\\s*)(\\d+)\\b");
        Matcher idm = idPattern.matcher(q);
        if (idm.find()) {
            String id = idm.group(1);
            if (id != null) entities.put("id", id);
        }
        if (("approve".equals(intent) || "reject".equals(intent)) && !entities.containsKey("id")) {
            Matcher num = Pattern.compile("\\b(\\d{1,10})\\b").matcher(q);
            if (num.find()) entities.put("id", num.group(1));
        }

        // If intent is approve/reject, attempt to extract a free-form reason introduced by common cue phrases.
        if (("approve".equals(intent) || "reject".equals(intent)) && !entities.containsKey("message")) {
            // Use original-cased text for the captured reason, but case-insensitive matching for cue phrases.
            Pattern reasonPattern = Pattern.compile("\\b(?:due to|because of|because|reason:?|reason is)\\s+(.+)$", Pattern.CASE_INSENSITIVE);
            Matcher rmatch = reasonPattern.matcher(text);
            if (rmatch.find()) {
                String reason = rmatch.group(1);
                if (reason != null) {
                    // Trim trailing UI timestamps or markers (e.g., "17/12/2025, 11:38:04" or trailing ";;;" annotations).
                    reason = reason.replaceAll("\\s*(?:\\d{1,2}/\\d{1,2}/\\d{4}.*)$", "");
                    reason = reason.replaceAll("\\s*;+.*$", "");
                    reason = reason.trim();
                    if (!reason.isBlank()) {
                        entities.put("message", reason);
                    }
                }
            }
        }

        // Message in quotes
        Pattern msgPattern = Pattern.compile("'([^']+)'|\"([^\"]+)\"");
        Matcher mm = msgPattern.matcher(text);
        if (mm.find()) {
            String msg = Optional.ofNullable(mm.group(1)).orElse(mm.group(2));
            if (msg != null) entities.put("message", msg);
        }
        // Date extraction using NameFinder (optional) and regex fallback
        String sentAtIso = extractIsoDateTime(text);
        if (sentAtIso != null) {
            // Normalize to Instant.parse-compatible string
            // ensure ends with 'Z'
            if (!sentAtIso.endsWith("Z") && !sentAtIso.matches(".*[+-]\\d{2}:?\\d{2}$")) {
                sentAtIso = sentAtIso.endsWith("Z") ? sentAtIso : sentAtIso + "Z";
            }
            entities.put("sentAt", sentAtIso);
        }

        // If create intent and pattern 'to <name> for <phrase>' is present, attempt to derive both category and message
        if ("create".equals(intent)) {
            // Fix: place '-' at the end of the character class so it is treated literally
            Pattern toFor = Pattern.compile("\\bto\\s+[a-zA-Z\\s]+?\\s+for\\s+([a-z0-9 ,.!?' -]+)$");
            Matcher tmm = toFor.matcher(q);
            if (tmm.find()) {
                String phraseLc = tmm.group(1).trim().replaceAll("\\s+", " ");
                if (!phraseLc.isEmpty()) {
                    int wordCount = phraseLc.split(" ").length;
                    boolean hasPunct = phraseLc.matches(".*[,.!?].*");
                    String category = null;
                    String messageText = phraseLc; // default: keep full phrase as message
                    if (wordCount <= 3 && !hasPunct) {
                        category = titleCase(phraseLc);
                        messageText = null; // short category-only
                    } else {
                        // Heuristic A: prefer known category phrases inside the phrase
                        String[][] knownPhrases = new String[][]{
                                {"good job"}, {"great job"}, {"excellent work"}, {"good work"},
                                {"innovation"}, {"leadership"}, {"teamwork"}, {"presentation"},
                                {"quality"}, {"excellence"}, {"collaboration"}, {"customer service"},
                                {"mentorship"}, {"delivery"}, {"performance"}, {"efficiency"}
                        };
                        String foundPhrase = null; int idx = -1;
                        for (String[] kw : knownPhrases) {
                            String k = kw[0];
                            int i = phraseLc.indexOf(k);
                            if (i >= 0 && i > idx) { idx = i; foundPhrase = k; }
                        }
                        if (foundPhrase != null) {
                            category = titleCase(foundPhrase);
                            // keep messageText as full phrase
                        } else {
                            // Heuristic B: trailing topic prepositional phrase -> category
                            Pattern tailTopic = Pattern.compile(".*\\b(in|on|about|regarding|re)\\s+(the\\s+)?([a-z][a-z\\s]{1,40})$", Pattern.CASE_INSENSITIVE);
                            Matcher mtopic = tailTopic.matcher(phraseLc);
                            if (mtopic.matches()) {
                                String cat = mtopic.group(3).trim().replaceAll("\\s+", " ");
                                if (!cat.isEmpty()) {
                                    category = titleCase(cat);
                                    int cut = mtopic.start(1);
                                    if (cut > 0) messageText = phraseLc.substring(0, cut).trim();
                                }
                            }
                        }
                        // If both a trailing topic and a known phrase exist, prefer the known phrase for category
                        if (phraseLc.contains("good job")) {
                            category = "Good Job";
                            // do not trim messageText; keep full phrase
                        } else if (phraseLc.contains("great job")) {
                            category = "Great Job";
                        } else if (phraseLc.contains("excellent work")) {
                            category = "Excellent Work";
                        } else if (phraseLc.contains("good work")) {
                            category = "Good Work";
                        }
                    }
                    if (category != null) entities.put("category", category);
                    if (!entities.containsKey("message") && messageText != null && !messageText.isBlank()) {
                        entities.put("message", messageText);
                    }
                }
            } else {
                // Fallback: use the last 'for <...>' clause as phrase (covers 'for <name> for <phrase>')
                int idx = q.lastIndexOf(" for ");
                if (idx >= 0 && idx + 5 < q.length()) {
                    String phraseLc = q.substring(idx + 5).trim().replaceAll("\\s+", " ");
                    if (!phraseLc.isEmpty()) {
                        int wordCount = phraseLc.split(" ").length;
                        boolean hasPunct = phraseLc.matches(".*[,.!?].*");
                        String category = null;
                        String messageText = phraseLc;
                        if (wordCount <= 3 && !hasPunct) {
                            category = titleCase(phraseLc);
                            messageText = null;
                        } else {
                            // Prefer known category phrases
                            String[][] knownPhrases = new String[][]{
                                    {"good job"}, {"great job"}, {"excellent work"}, {"good work"},
                                    {"innovation"}, {"leadership"}, {"teamwork"}, {"presentation"},
                                    {"quality"}, {"excellence"}, {"collaboration"}, {"customer service"},
                                    {"mentorship"}, {"delivery"}, {"performance"}, {"efficiency"}
                            };
                            String foundPhrase = null; int best = -1;
                            for (String[] kw : knownPhrases) {
                                String k = kw[0];
                                int i = phraseLc.indexOf(k);
                                if (i >= 0 && k.length() > best) { best = k.length(); foundPhrase = k; }
                            }
                            if (foundPhrase != null) {
                                category = titleCase(foundPhrase);
                            } else {
                                // Trailing topic
                                Pattern tailTopic = Pattern.compile(".*\\b(in|on|about|regarding|re)\\s+(the\\s+)?([a-z][a-z\\s]{1,40})$", Pattern.CASE_INSENSITIVE);
                                Matcher mtopic = tailTopic.matcher(phraseLc);
                                if (mtopic.matches()) {
                                    String cat = mtopic.group(3).trim().replaceAll("\\s+", " ");
                                    if (!cat.isEmpty()) {
                                        category = titleCase(cat);
                                        int cut = mtopic.start(1);
                                        if (cut > 0) messageText = phraseLc.substring(0, cut).trim();
                                    }
                                }
                            }
                        }
                        if (category != null) entities.put("category", category);
                        if (!entities.containsKey("message") && messageText != null && !messageText.isBlank()) {
                            entities.put("message", messageText);
                        }
                    }
                }
            }
        }

        // If create intent and neither 'to <name> for <phrase>' nor fallback last 'for <...>' produced a phrase, use chunker to extract a likely phrase
        if ("create".equals(intent) && !entities.containsKey("message") && chunker != null && tokenizer != null) {
            String[] raw = tokenizer.tokenize(text);
            String[] tags = posTagger != null ? posTagger.tag(raw) : null;
            if (tags != null) {
                Span[] spans = chunker.chunkAsSpans(raw, tags);
                String recName = entities.get("recipientName");
                String bestNP = null;
                for (Span sp : spans) {
                    if (!"NP".equals(sp.getType())) continue;
                    String np = join(raw, sp.getStart(), sp.getEnd());
                    if (recName != null && np.equalsIgnoreCase(recName)) continue;
                    bestNP = np;
                }
                if (bestNP != null && !bestNP.isBlank()) {
                    String phraseLc = bestNP.trim().toLowerCase(Locale.ROOT);
                    String category = null;
                    String messageText = bestNP.trim();
                    String[][] knownPhrases = new String[][]{
                            {"good job"}, {"great job"}, {"excellent work"}, {"good work"},
                            {"innovation"}, {"leadership"}, {"teamwork"}, {"presentation"},
                            {"quality"}, {"excellence"}, {"collaboration"}, {"customer service"},
                            {"mentorship"}, {"delivery"}, {"performance"}, {"efficiency"}
                    };
                    String foundPhrase = null; int best = -1;
                    for (String[] kw : knownPhrases) {
                        String k = kw[0];
                        int i = phraseLc.indexOf(k);
                        if (i >= 0 && k.length() > best) { best = k.length(); foundPhrase = k; }
                    }
                    if (foundPhrase != null) {
                        category = titleCase(foundPhrase);
                      }
                    if (category != null) entities.put("category", category);
                    if (!entities.containsKey("message")) entities.put("message", messageText);
                }
            }
        }

        // Team/Unit keywords (idempotent if set earlier)
        if (q.contains("team")) entities.put("scope", "TEAM");
        if (q.contains("unit")) entities.put("scope", "UNIT");

        // Guard: phrases like 'my team', 'our team', 'the team' should not be treated as person names.
        // If they were captured as recipient/sender names, drop them and enforce TEAM scope instead.
        String rnGuard = Optional.ofNullable(entities.get("recipientName")).map(String::trim).orElse(null);
        String snGuard = Optional.ofNullable(entities.get("senderName")).map(String::trim).orElse(null);
        if (rnGuard != null) {
            String l = rnGuard.toLowerCase(Locale.ROOT);
            if (l.equals("my team") || l.equals("our team") || l.equals("the team") || l.equals("team")) {
                entities.remove("recipientName");
                entities.put("scope", "TEAM");
            } else if (l.equals("my unit") || l.equals("our unit") || l.equals("the unit") || l.equals("unit")) {
                entities.remove("recipientName");
                entities.put("scope", "UNIT");
            }
        }
        if (snGuard != null) {
            String l = snGuard.toLowerCase(Locale.ROOT);
            if (l.equals("my team") || l.equals("our team") || l.equals("the team") || l.equals("team")) {
                entities.remove("senderName");
                entities.put("scope", "TEAM");
            } else if (l.equals("my unit") || l.equals("our unit") || l.equals("the unit") || l.equals("unit")) {
                entities.remove("senderName");
                entities.put("scope", "UNIT");
            }
        }

        // Level keywords (idempotent if already set)
        if (tset.contains("gold")) entities.put("level", "Gold");
        else if (tset.contains("silver")) entities.put("level", "Silver");
        else if (tset.contains("bronze")) entities.put("level", "Bronze");
        // Type keywords (idempotent if already set)
        if (tset.contains("award")) entities.put("type", "Award");
        else if (tset.contains("ecard") && tset.contains("points")) entities.put("type", "ecard with points");
        else if (tset.contains("ecard")) entities.put("type", "ecard");

        // Provide raw text for downstream DB-only resolution
        entities.put("rawText", text);

        result.put("intent", intent);
        result.put("entities", entities);
        return result;
    }

    private int scoreIntent(Set<String> tokens, List<String> keywords) {
        int score = 0;
        for (String kw : keywords) {
            if (tokens.contains(kw)) score++;
        }
        return score;
    }

    // New helper: earliest index of any needle in haystack, -1 if none
    private int indexOfAny(String haystack, List<String> needles) {
        int idx = -1;
        for (String n : needles) {
            int i = haystack.indexOf(n);
            if (i >= 0 && (idx < 0 || i < idx)) idx = i;
        }
        return idx;
    }

    private String titleCase(String input) {
        if (input == null || input.isEmpty()) return input;
        String[] words = input.split(" ");
        StringBuilder titleCase = new StringBuilder();
        for (String word : words) {
            if (titleCase.length() > 0) titleCase.append(' ');
            titleCase.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1).toLowerCase());
        }
        return titleCase.toString();
    }

    private String join(String[] tokens, int start, int end) {
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < end; i++) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(tokens[i]);
        }
        return sb.toString();
    }

    private String extractIsoDateTime(String text) {
        // First, try to parse as ISO instant
        try {
            Instant instant = Instant.parse(text.trim());
            return instant.toString(); // toString() gives us the ISO 8601 representation
        } catch (DateTimeParseException e) {
            // Ignore, will try regex fallback
        }
        // Regex fallback: match common date/time patterns and convert to ISO
        // This is a simplified example and may not cover all cases
        Pattern pattern = Pattern.compile(
                "(\\d{1,4}[-/\\.]\\d{1,2}[-/\\.]\\d{1,4})" + // Date: yyyy-mm-dd or similar
                "(?:[ T](\\d{1,2}:\\d{2}(?::\\d{2})?)([+-]\\d{2}:?\\d{2}|Z)?)?",
                Pattern.CASE_INSENSITIVE);
        Matcher matcher = pattern.matcher(text);
        if (matcher.find()) {
            String datePart = matcher.group(1);
            String timePart = matcher.group(2);
            String zonePart = matcher.group(3);
            // Combine date and time parts, adjust timezone if necessary
            String isoDateTime = datePart;
            if (timePart != null) {
                isoDateTime += "T" + timePart;
                if (zonePart != null) {
                    isoDateTime += zonePart;
                } else {
                    isoDateTime += "Z"; // Assume UTC if no zone info
                }
            }
            return isoDateTime;
        }
        return null;
    }
}
