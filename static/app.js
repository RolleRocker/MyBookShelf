// ========================================
// MyBookShelf — Frontend Application
// ========================================

const API = "";
// The session token lives in an HttpOnly cookie that page scripts can't read (so an XSS
// can't steal it); same-origin fetch() sends it automatically. localStorage only keeps
// the username as a UI hint — the server's 401 is the source of truth.
localStorage.removeItem('token'); // left over from before cookie sessions
function isAuthenticated() { return !!localStorage.getItem('username'); }
function handleAuthExpired() {
  localStorage.removeItem('username');
  window.location.href = '/login.html';
}
let currentFilter = "all";
let allBooks = [];
let groupByAuthor = false;
let groupBySeries = false;
let currentFormat = "";
let currentSeriesFilter = "";
let searchQuery = "";
let currentSubjectFilter = "";
let currentSort = "";
let currentPage = 1;
let pageSize = 20;
let totalPages = 1;
const pollingTimers = new Map();
const pendingDeletes = new Map(); // bookId -> timer; hidden from view until committed
let allShelves = [];
let activeShelfId = null;
let activeShelfData = null;

const SHELF_COLORS = [
  { hex: "#C4975A", name: "Antique Gold" },
  { hex: "#8B4513", name: "Saddle Brown" },
  { hex: "#6B2D2D", name: "Deep Crimson" },
  { hex: "#2D5016", name: "Forest Green" },
  { hex: "#1B3A5C", name: "Navy Blue" },
  { hex: "#5C3D6E", name: "Royal Purple" },
  { hex: "#7A6652", name: "Weathered Bronze" },
  { hex: "#4A6741", name: "Sage Green" },
  { hex: "#8B6914", name: "Dark Amber" },
  { hex: "#4A4A6A", name: "Slate Blue" },
];

// ---- DOM References ----

const bookGrid = document.getElementById("book-grid");
const emptyState = document.getElementById("empty-state");
const isbnInput = document.getElementById("isbn-input");
const addBtn = document.getElementById("add-btn");
const isbnError = document.getElementById("isbn-error");
const editModal = document.getElementById("edit-modal");
const editForm = document.getElementById("edit-form");
const editId = document.getElementById("edit-id");
const editTitle = document.getElementById("edit-title");
const editAuthor = document.getElementById("edit-author");
const editGenre = document.getElementById("edit-genre");
const editRating = document.getElementById("edit-rating");
const editStatus = document.getElementById("edit-status");
const editProgress = document.getElementById("edit-progress");
const editReview = document.getElementById("edit-review");
const progressGroup = document.getElementById("progress-group");
const modalClose = document.getElementById("modal-close");
const modalCancel = document.getElementById("modal-cancel");
const filterTabs = document.querySelectorAll(".filter-tab");
const toastContainer = document.getElementById("toast-container");
const scanBtn = document.getElementById("scan-btn");
const scannerModal = document.getElementById("scanner-modal");
const scannerClose = document.getElementById("scanner-close");
const scannerError = document.getElementById("scanner-error");
const groupToggle = document.getElementById("group-toggle");
const groupSeriesToggle = document.getElementById("group-series-toggle");
const formatFilter = document.getElementById("format-filter");
const editFormat = document.getElementById("edit-format");
const editSeries = document.getElementById("edit-series");
const editSeriesNumber = document.getElementById("edit-series-number");
const refreshBtn = document.getElementById("refresh-library-btn");
const searchInput = document.getElementById("search-input");
const sortSelect = document.getElementById("sort-select");

// Shelf DOM references
const shelfSidebar = document.getElementById("shelf-sidebar");
const shelfList = document.getElementById("shelf-list");
const sidebarAllBooks = document.getElementById("sidebar-all-books");
const newShelfBtn = document.getElementById("new-shelf-btn");
const sidebarToggle = document.getElementById("sidebar-toggle");
const shelfStatsBar = document.getElementById("shelf-stats-bar");
const shelfModal = document.getElementById("shelf-modal");
const shelfForm = document.getElementById("shelf-form");
const shelfEditId = document.getElementById("shelf-edit-id");
const shelfNameInput = document.getElementById("shelf-name");
const shelfDescInput = document.getElementById("shelf-description");
const shelfNotesGroup = document.getElementById("shelf-notes-group");
const shelfNotesInput = document.getElementById("shelf-notes");
const shelfColorPicker = document.getElementById("shelf-color-picker");
const shelfSortGroup = document.getElementById("shelf-sort-group");
const shelfSortSelect = document.getElementById("shelf-sort");
const shelfModalTitle = document.getElementById("shelf-modal-title");
const shelfModalClose = document.getElementById("shelf-modal-close");
const shelfModalCancel = document.getElementById("shelf-modal-cancel");
const shelfDeleteBtn = document.getElementById("shelf-delete-btn");
const shelfSaveBtn = document.getElementById("shelf-save-btn");
const bookShelvesCheckboxes = document.getElementById(
  "book-shelves-checkboxes",
);

// ---- ISBN Validation ----

function isValidIsbn(isbn) {
  if (!isbn) return false;
  const cleaned = isbn.trim();
  if (cleaned.length === 13) return /^\d{13}$/.test(cleaned);
  if (cleaned.length === 10) return /^\d{9}[\dX]$/.test(cleaned);
  return false;
}

// ---- API Helpers ----

async function apiGet(path) {
  const resp = await fetch(API + path);
  if (resp.status === 401) { handleAuthExpired(); return; }
  if (!resp.ok) throw new Error(`GET ${path} failed: ${resp.status}`);
  return resp.json();
}

function jsonHeaders() {
  return { "Content-Type": "application/json" };
}

async function apiPost(path, body) {
  const resp = await fetch(API + path, {
    method: "POST",
    headers: jsonHeaders(),
    body: JSON.stringify(body),
  });
  if (resp.status === 401) { handleAuthExpired(); return; }
  if (!resp.ok) {
    const err = await resp.json().catch(() => ({}));
    throw new Error(err.error || `POST failed: ${resp.status}`);
  }
  return resp.json();
}

async function apiPut(path, body) {
  const resp = await fetch(API + path, {
    method: "PUT",
    headers: jsonHeaders(),
    body: JSON.stringify(body),
  });
  if (resp.status === 401) { handleAuthExpired(); return; }
  if (!resp.ok) {
    const err = await resp.json().catch(() => ({}));
    throw new Error(err.error || `PUT failed: ${resp.status}`);
  }
  return resp.json();
}

async function apiDelete(path) {
  const resp = await fetch(API + path, { method: "DELETE" });
  if (resp.status === 401) { handleAuthExpired(); return; }
  if (!resp.ok && resp.status !== 204)
    throw new Error(`DELETE failed: ${resp.status}`);
}

// ---- Toast Notifications ----

/**
 * @param action optional { label, onClick, duration } — adds a button (e.g. "Undo") to the toast
 */
function showToast(message, type = "success", action = null) {
  const toast = document.createElement("div");
  toast.className = `toast ${type}`;
  const text = document.createElement("span");
  text.textContent = message;
  toast.appendChild(text);

  const dismiss = () => {
    if (!toast.parentNode || toast.classList.contains("toast-out")) return;
    toast.classList.add("toast-out");
    toast.addEventListener("animationend", () => toast.remove());
    setTimeout(() => {
      if (toast.parentNode) toast.remove();
    }, 500);
  };

  if (action) {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "toast-action";
    btn.textContent = action.label;
    btn.addEventListener("click", () => {
      action.onClick();
      dismiss();
    });
    toast.appendChild(btn);
  }
  toastContainer.appendChild(toast);
  setTimeout(dismiss, action?.duration || 4500);
}

// ---- Status Helpers ----

function statusLabel(status) {
  switch (status) {
    case "WANT_TO_READ":
      return "Want to Read";
    case "READING":
      return "Reading";
    case "FINISHED":
      return "Finished";
    case "DNF":
      return "Did Not Finish";
    default:
      return status;
  }
}

function statusClass(status) {
  switch (status) {
    case "WANT_TO_READ":
      return "want";
    case "READING":
      return "reading";
    case "FINISHED":
      return "finished";
    case "DNF":
      return "dnf";
    default:
      return "";
  }
}

// ---- Render Book Card ----

function renderStars(rating, bookId) {
  let html = "";
  for (let i = 1; i <= 5; i++) {
    const isFull = rating >= i;
    const isHalf = !isFull && rating >= i - 0.5;
    let cls = "star";
    if (isFull) cls += " filled";
    else if (isHalf) cls += " half-filled";
    html += `<button class="${cls}" data-value="${i}" data-book="${bookId}" aria-label="${i} star${i > 1 ? "s" : ""}">` +
      `<span class="star-bg">&#9733;</span>` +
      `<span class="star-half-fill">&#9733;</span>` +
      `</button>`;
  }
  return html;
}

const FORMAT_LABELS = {
  AUDIOBOOK: "\u{1F3A7} Audiobook",
  EBOOK: "\u{1F4F1} E-book",
  PRINT: "\u{1F4D6} Print",
};

/** "Cradle #10" or "Cradle" when there is no number; whole numbers print without ".0". */
function seriesLabel(book) {
  return book.seriesNumber != null ? `${book.series} #${book.seriesNumber}` : book.series;
}

function normalizeSeries(name) {
  return (name || "").trim().toLowerCase();
}

function setSeriesFilter(name) {
  currentSeriesFilter = name || "";
  if (currentSeriesFilter) {
    currentSort = "series,asc";
    sortSelect.value = currentSort;
  }
  currentPage = 1;
  refreshCurrentView();
}

// Audible Plus titles (included with the membership, not bought) carry this tag
const PLUS_TAG = "Audible Plus";

function createBookCard(book) {
  const card = document.createElement("div");
  const isPlus = Array.isArray(book.subjects) && book.subjects.includes(PLUS_TAG);
  card.className = `book-card${book.readStatus === "DNF" ? " dnf" : ""}${isPlus ? " plus-title" : ""}`;
  card.dataset.id = book.id;
  card.setAttribute("draggable", "true");
  card.style.animationDelay = `${Math.random() * 0.15}s`;

  const isLoading = !book.title;
  const titleText = book.title || "Loading...";
  const authorText = book.author || "";
  const rating = book.rating || 0;

  let metaParts = [];
  if (book.publisher) metaParts.push(book.publisher);
  if (book.publishDate) metaParts.push(book.publishDate);
  if (book.pageCount) metaParts.push(book.pageCount + " pages");
  const metaText = metaParts.join(" \u00B7 ");

  card.innerHTML = `
        <div class="book-cover" id="cover-${book.id}">
            <div class="cover-placeholder">
                <svg width="32" height="40" viewBox="0 0 32 40" fill="none">
                    <rect x="2" y="0" width="28" height="40" rx="2" stroke="currentColor" stroke-width="1.5" fill="none"/>
                    <line x1="8" y1="10" x2="24" y2="10" stroke="currentColor" stroke-width="1" opacity="0.4"/>
                    <line x1="8" y1="14" x2="20" y2="14" stroke="currentColor" stroke-width="1" opacity="0.3"/>
                    <line x1="8" y1="18" x2="22" y2="18" stroke="currentColor" stroke-width="1" opacity="0.2"/>
                </svg>
                ${isLoading ? "" : `<span class="cover-placeholder-title">${escapeHtml(titleText)}</span>`}
            </div>
        </div>
        <div class="book-info">
            <div class="book-title${isLoading ? " loading" : ""}">${escapeHtml(titleText)}</div>
            ${authorText ? `<div class="book-author">${escapeHtml(authorText)}</div>` : ""}
            ${book.series ? `<a class="book-series" href="#" data-series="${escapeHtml(book.series)}" title="Show this series">${escapeHtml(seriesLabel(book))}</a>` : ""}
            <div class="book-badges">
                ${FORMAT_LABELS[book.format] ? `<span class="badge badge-format">${FORMAT_LABELS[book.format]}</span>` : ""}
                ${book.genre ? `<span class="badge badge-genre">${escapeHtml(book.genre)}</span>` : ""}
                <span class="badge badge-status ${statusClass(book.readStatus)}">${statusLabel(book.readStatus)}</span>
            </div>
            ${book.startedAt || book.finishedAt ? `<div class="book-dates">${book.startedAt ? `Started ${formatDate(book.startedAt)}` : ""}${book.startedAt && book.finishedAt ? " · " : ""}${book.finishedAt ? `Finished ${formatDate(book.finishedAt)}` : ""}</div>` : ""}
            <div class="book-stars">${renderStars(rating, book.id)}</div>
            ${
              (book.readStatus === "READING" || book.readStatus === "DNF") &&
              book.readingProgress != null
                ? `<div class="progress-bar-wrap" title="${book.readingProgress}% read">
                     <div class="progress-bar-fill" style="width:${book.readingProgress}%"></div>
                   </div>`
                : ""
            }
            ${metaText ? `<div class="book-meta">${escapeHtml(metaText)}</div>` : ""}
            ${
              book.subjects && book.subjects.length > 0
                ? `<div class="subject-tags">${book.subjects
                    .slice(0, 4)
                    .map(
                      (s) =>
                        `<button class="subject-tag${s === PLUS_TAG ? " plus" : ""}${currentSubjectFilter && s.toLowerCase() === currentSubjectFilter.toLowerCase() ? " active-filter" : ""}" data-subject="${escapeHtml(s)}" type="button" title="Filter by ${escapeHtml(s)}">${escapeHtml(s)}</button>`,
                    )
                    .join("")}</div>`
                : ""
            }
            ${renderShelfTags(book)}
            ${book.review ? `<button class="review-toggle" data-id="${book.id}" type="button" title="Show notes/review">&#128221; Notes</button><div class="book-review" id="review-${book.id}" hidden><p class="review-text">${escapeHtml(book.review)}</p></div>` : ""}
            <div class="book-actions">
                <button class="btn-edit" data-id="${book.id}">Edit</button>
                <button class="btn-delete" data-id="${book.id}">Delete</button>
            </div>
        </div>
    `;

  // Load cover image
  loadCover(book);

  // Setup drag start for book-to-shelf
  initBookDrag(card, book);

  return card;
}

function loadCover(book) {
  if (!book.coverUrl) return;
  const img = new Image();
  img.onload = () => {
    const container = document.getElementById(`cover-${book.id}`);
    if (container) {
      container.innerHTML = "";
      img.alt = book.title || "Book cover";
      container.appendChild(img);
    }
  };
  img.onerror = () => {}; // Keep placeholder on error
  img.src = `/books/${book.id}/cover`;
}

function formatDate(dateStr) {
  const [y, m, d] = dateStr.split("-");
  const date = new Date(+y, +m - 1, +d);
  return date.toLocaleDateString("en-US", { month: "short", day: "numeric", year: "numeric" });
}

function escapeHtml(str) {
  return str
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#039;");
}

function sanitizeColor(color) {
  if (!color) return "";
  return color.replace(/[^a-zA-Z0-9#(),.\s%-]/g, "");
}

// ---- Filtered Books ----

/** Series name first (books without a series last), then series number, then title. */
function compareBySeries(a, b) {
  const as = normalizeSeries(a.series);
  const bs = normalizeSeries(b.series);
  if (as !== bs) {
    if (!as) return 1;
    if (!bs) return -1;
    return as.localeCompare(bs, undefined, { sensitivity: "base" });
  }
  const an = a.seriesNumber != null ? a.seriesNumber : Infinity;
  const bn = b.seriesNumber != null ? b.seriesNumber : Infinity;
  if (an !== bn) return an < bn ? -1 : 1;
  return (a.title || "").localeCompare(b.title || "", undefined, { sensitivity: "base" });
}

function getSortedBooks(books) {
  if (!currentSort) return books;
  if (currentSort === "series,asc") return [...books].sort(compareBySeries);
  const [field, dir] = currentSort.split(",");
  const asc = dir !== "desc";
  return [...books].sort((a, b) => {
    let av, bv;
    if (field === "purchased") {
      // Books without a purchase date (e.g. Audible Plus titles) stay last in both directions
      if (!a.purchasedAt || !b.purchasedAt) return (!a.purchasedAt) - (!b.purchasedAt);
    }
    if (field === "title") {
      av = (a.title || "").toLowerCase();
      bv = (b.title || "").toLowerCase();
    } else if (field === "author") {
      av = (a.author || "").toLowerCase();
      bv = (b.author || "").toLowerCase();
    } else if (field === "rating") {
      av = a.rating || 0;
      bv = b.rating || 0;
    } else if (field === "created") {
      av = a.createdAt || "";
      bv = b.createdAt || "";
    } else if (field === "purchased") {
      av = a.purchasedAt;
      bv = b.purchasedAt;
    } else return 0;
    if (av < bv) return asc ? -1 : 1;
    if (av > bv) return asc ? 1 : -1;
    return 0;
  });
}

/** Format and series filters, shared by the library and shelf views. */
function applyFormatSeriesFilters(books) {
  if (currentFormat) {
    books = books.filter((b) => b.format === currentFormat);
  }
  if (currentSeriesFilter) {
    const key = normalizeSeries(currentSeriesFilter);
    books = books.filter((b) => normalizeSeries(b.series) === key);
  }
  return books;
}

function getFilteredBooks() {
  let books = allBooks.filter((b) => !pendingDeletes.has(b.id));
  if (searchQuery) {
    const q = searchQuery.toLowerCase();
    books = books.filter(
      (b) =>
        (b.title && b.title.toLowerCase().includes(q)) ||
        (b.author && b.author.toLowerCase().includes(q)),
    );
  }
  if (currentSubjectFilter) {
    const sq = currentSubjectFilter.toLowerCase();
    books = books.filter(
      (b) => b.subjects && b.subjects.some((s) => s.toLowerCase() === sq),
    );
  }
  books = applyFormatSeriesFilters(books);
  if (currentFilter !== "all") {
    books = books.filter((b) => b.readStatus === currentFilter);
  }
  return getSortedBooks(books);
}

function updateSubjectFilterChip() {
  const chip = document.getElementById("active-tag-filter");
  if (!chip) return;
  if (currentSubjectFilter) {
    document.getElementById("active-tag-label").textContent =
      currentSubjectFilter;
    chip.hidden = false;
  } else {
    chip.hidden = true;
  }
}

function updateSeriesFilterChip() {
  const chip = document.getElementById("active-series-filter");
  if (!chip) return;
  if (currentSeriesFilter) {
    document.getElementById("active-series-label").textContent = currentSeriesFilter;
    chip.hidden = false;
  } else {
    chip.hidden = true;
  }
}

// ---- Pagination ----

function renderFilteredBooks() {
  const filtered = getFilteredBooks();
  totalPages = Math.max(1, Math.ceil(filtered.length / pageSize));
  if (currentPage > totalPages) currentPage = totalPages;
  const startIdx = (currentPage - 1) * pageSize;
  const pageItems = filtered.slice(startIdx, startIdx + pageSize);
  renderBooks(pageItems);
  updatePaginationNav();
}

function updatePaginationNav() {
  const nav = document.getElementById("pagination-nav");
  const info = document.getElementById("page-info");
  const prev = document.getElementById("prev-page");
  const next = document.getElementById("next-page");
  if (!nav) return;

  const filtered = getFilteredBooks();
  totalPages = Math.max(1, Math.ceil(filtered.length / pageSize));
  if (currentPage > totalPages) currentPage = totalPages;

  nav.style.display = filtered.length > pageSize ? "flex" : "none";
  info.textContent = "Page " + currentPage + " of " + totalPages;
  prev.disabled = currentPage <= 1;
  next.disabled = currentPage >= totalPages;
}

// ---- Render All Books ----

let lastRenderedBooks = [];

function renderBooks(books) {
  books = books.filter((b) => !pendingDeletes.has(b.id));
  lastRenderedBooks = books;
  updateSubjectFilterChip();
  updateSeriesFilterChip();
  const grouped = groupByAuthor || groupBySeries;
  bookGrid.innerHTML = "";
  bookGrid.classList.toggle("grouped", grouped);
  if (books.length === 0) {
    emptyState.hidden = false;
  } else {
    emptyState.hidden = true;
    if (grouped) {
      renderBooksGrouped(books, groupBySeries ? SERIES_GROUPING : AUTHOR_GROUPING);
    } else {
      books.forEach((book) => {
        bookGrid.appendChild(createBookCard(book));
      });
    }
  }
}

function normalizeAuthor(author) {
  if (!author) return "";
  return author.trim().replace(/\s+/g, " ").toLowerCase();
}

/**
 * Sort key that orders authors by surname: "Erich Gamma" -> "gamma erich",
 * "Gamma, Erich" -> "gamma erich", "Erich Gamma, Richard Helm" -> first author's surname,
 * "Martin Luther King Jr." -> "king martin luther".
 */
function authorSortKey(name) {
  const n = (name || "").trim().replace(/\s+/g, " ");
  let first = n;
  const comma = n.indexOf(",");
  if (comma > 0) {
    const before = n.slice(0, comma).trim();
    const after = n.slice(comma + 1).trim();
    if (!before.includes(" ") && after && !/^(jr|sr|ii|iii|iv)\.?$/i.test(after)) {
      return `${before} ${after}`.toLowerCase(); // already "Surname, Given"
    }
    first = before; // several authors: sort by the first one
  }
  first = first.split(/\s+(?:and|&)\s+/i)[0];
  const parts = first.split(" ");
  let surname = parts.pop();
  if (parts.length && /^(jr|sr|ii|iii|iv)\.?$/i.test(surname)) surname = parts.pop();
  return `${surname} ${parts.join(" ")} ${n}`.toLowerCase();
}

/** Number of columns the book grid currently lays out. */
function gridColumnCount() {
  const cols = getComputedStyle(bookGrid).gridTemplateColumns.split(" ").filter(Boolean);
  return Math.max(1, cols.length);
}

const AUTHOR_GROUPING = {
  key: (book) => normalizeAuthor(book.author) || "_unknown",
  label: (book) => book.author || "Unknown Author",
  groupSortKey: authorSortKey,
  compareBooks: (a, b) =>
    (a.title || "").localeCompare(b.title || "", undefined, { sensitivity: "base" }),
};

const SERIES_GROUPING = {
  key: (book) => normalizeSeries(book.series) || "_unknown",
  label: (book) => (book.series ? book.series.trim() : "No series"),
  groupSortKey: (label) => label,
  compareBooks: compareBySeries,
};

function renderBooksGrouped(books, grouping = AUTHOR_GROUPING) {
  const groups = new Map();
  const displayNames = new Map(); // key -> best display name
  books.forEach((book) => {
    const key = grouping.key(book);
    if (!groups.has(key)) {
      groups.set(key, []);
      displayNames.set(key, grouping.label(book));
    }
    groups.get(key).push(book);
  });

  const sortedKeys = [...groups.keys()].sort((a, b) => {
    if (a === "_unknown") return 1;
    if (b === "_unknown") return -1;
    const sortKey = grouping.groupSortKey || ((n) => authorSortKey(n));
    return sortKey(displayNames.get(a)).localeCompare(
      sortKey(displayNames.get(b)), undefined, { sensitivity: "base" });
  });
  // Each section spans as many columns as it has books (up to the full row), so
  // groups with one or two books sit side by side instead of each taking a whole row.
  const columns = gridColumnCount();

  sortedKeys.forEach((key) => {
    const authorBooks = groups.get(key);
    const displayName = displayNames.get(key);
    authorBooks.sort(grouping.compareBooks);

    const span = Math.min(authorBooks.length, columns);
    const section = document.createElement("section");
    section.className = "author-section";
    section.style.gridColumn = `span ${span}`;
    section.innerHTML = `<h3 class="author-heading">${escapeHtml(displayName)} <span class="author-count">${authorBooks.length}</span></h3>`;
    const sectionGrid = document.createElement("div");
    sectionGrid.className = "author-books";
    sectionGrid.style.gridTemplateColumns = `repeat(${span}, minmax(0, 1fr))`;
    authorBooks.forEach((book) => {
      sectionGrid.appendChild(createBookCard(book));
    });
    section.appendChild(sectionGrid);
    bookGrid.appendChild(section);
  });
}

let lastGroupedColumns = 0;
let groupResizeTimer;
window.addEventListener("resize", () => {
  if (!groupByAuthor && !groupBySeries) return;
  clearTimeout(groupResizeTimer);
  groupResizeTimer = setTimeout(() => {
    const cols = gridColumnCount();
    if (cols !== lastGroupedColumns) {
      lastGroupedColumns = cols;
      renderBooks(lastRenderedBooks);
    }
  }, 150);
});

// ---- Update Counts ----

function updateCounts(books) {
  books = books.filter((b) => !pendingDeletes.has(b.id));
  document.getElementById("count-all").textContent = books.length;
  document.getElementById("count-want").textContent = books.filter(
    (b) => b.readStatus === "WANT_TO_READ",
  ).length;
  document.getElementById("count-reading").textContent = books.filter(
    (b) => b.readStatus === "READING",
  ).length;
  document.getElementById("count-finished").textContent = books.filter(
    (b) => b.readStatus === "FINISHED",
  ).length;
  document.getElementById("count-dnf").textContent = books.filter(
    (b) => b.readStatus === "DNF",
  ).length;
}

// ---- Load Books ----

async function loadBooks() {
  try {
    const books = await apiGet("/books");
    allBooks = books;
    if (activeShelfId) {
      await loadShelfBooks(activeShelfId); // also updates the counts for the shelf
    } else {
      renderFilteredBooks();
      updateCounts(books);
    }
    loadShelves();
  } catch (e) {
    showToast("Failed to load books", "error");
  }
}

// ---- Add Book ----

async function addBook() {
  const isbn = isbnInput.value.trim();
  isbnError.hidden = true;

  if (!isbn) {
    isbnError.textContent = "Please enter an ISBN";
    isbnError.hidden = false;
    return;
  }

  if (!isValidIsbn(isbn)) {
    isbnError.textContent =
      "Invalid ISBN format. Must be 10 or 13 digits (ISBN-10 may end in X).";
    isbnError.hidden = false;
    return;
  }

  try {
    addBtn.disabled = true;
    const book = await apiPost("/books", { isbn, readStatus: "WANT_TO_READ" });
    isbnInput.value = "";
    showToast("Book added! Fetching details...");

    // Switch to "All Books" view to see the new book
    if (activeShelfId) {
      clearShelfFilter();
    }
    if (currentFilter !== "all") {
      setFilter("all");
    }

    await loadBooks();
    loadCurrentGoal();

    // Start polling for enrichment if title is missing
    if (!book.title) {
      pollForEnrichment(book.id);
    }
  } catch (e) {
    showToast(e.message || "Failed to add book", "error");
  } finally {
    addBtn.disabled = false;
  }
}

// ---- Polling for Enrichment ----

function pollForEnrichment(bookId) {
  // Stop any existing poll for this book
  if (pollingTimers.has(bookId)) {
    clearInterval(pollingTimers.get(bookId));
  }

  let elapsed = 0;
  const interval = setInterval(async () => {
    elapsed += 2000;
    if (elapsed > 30000) {
      clearInterval(interval);
      pollingTimers.delete(bookId);
      showToast("Could not find book info. You can edit it manually.", "error");
      return;
    }

    try {
      const book = await apiGet(`/books/${bookId}`);
      if (book.title) {
        clearInterval(interval);
        pollingTimers.delete(bookId);
        updateCardInPlace(book);
        showToast(`"${book.title}" enriched!`);
      }
    } catch (e) {
      // Book might have been deleted; stop polling
      clearInterval(interval);
      pollingTimers.delete(bookId);
    }
  }, 2000);

  pollingTimers.set(bookId, interval);
}

function updateCardInPlace(book) {
  const existingCard = bookGrid.querySelector(`[data-id="${book.id}"]`);
  if (!existingCard) return;

  const newCard = createBookCard(book);
  newCard.style.animation = "none"; // Don't re-animate
  existingCard.replaceWith(newCard);

  // Also update allBooks cache
  const idx = allBooks.findIndex((b) => b.id === book.id);
  if (idx >= 0) allBooks[idx] = book;
}

// ---- Quick Star Rating ----

function handleStarClick(bookId, value) {
  apiPut(`/books/${bookId}`, { rating: value })
    .then((updatedBook) => {
      if (updatedBook) updateCardInPlace(updatedBook);
    })
    .catch(() => showToast("Failed to update rating", "error"));
}

function getStarRatingFromEvent(e) {
  const star = e.target.closest(".star");
  if (!star) return null;
  const value = parseInt(star.dataset.value);
  const rect = star.getBoundingClientRect();
  const x = e.clientX - rect.left;
  const isLeftHalf = x < rect.width / 2;
  return isLeftHalf ? value - 0.5 : value;
}

// ---- Edit Modal ----

let seriesNamesLoaded = false;

/** Fills the series datalist from GET /series once per page load. */
async function loadSeriesNames() {
  if (seriesNamesLoaded) return;
  seriesNamesLoaded = true;
  try {
    const series = await apiGet("/series");
    const list = document.getElementById("series-names");
    list.innerHTML = "";
    (series || []).forEach((s) => {
      const option = document.createElement("option");
      option.value = s.name;
      list.appendChild(option);
    });
  } catch (e) {
    seriesNamesLoaded = false;
  }
}

function openEditModal(bookId) {
  const book = allBooks.find((b) => b.id === bookId);
  if (!book) return;

  editId.value = book.id;
  editTitle.value = book.title || "";
  editAuthor.value = book.author || "";
  editGenre.value = book.genre || "";
  editFormat.value = book.format || "";
  editSeries.value = book.series || "";
  editSeriesNumber.value = book.seriesNumber != null ? book.seriesNumber : "";
  loadSeriesNames();
  editStatus.value = book.readStatus;
  editProgress.value = book.readingProgress != null ? book.readingProgress : "";
  progressGroup.hidden =
    book.readStatus !== "READING" && book.readStatus !== "DNF";

  // Set star rating (supports half-stars)
  const stars = editRating.querySelectorAll(".star");
  const rating = book.rating || 0;
  stars.forEach((star) => {
    const sv = parseInt(star.dataset.value);
    const isFull = rating >= sv;
    const isHalf = !isFull && rating >= sv - 0.5;
    star.classList.toggle("filled", isFull);
    star.classList.toggle("half-filled", isHalf);
  });
  editRating.dataset.currentValue = rating;

  editReview.value = book.review || "";

  // Set date fields
  document.getElementById("edit-started").value = book.startedAt || "";
  document.getElementById("edit-finished").value = book.finishedAt || "";
  document.getElementById("edit-purchased").value = book.purchasedAt || "";

  // Populate shelf checkboxes
  populateBookShelfCheckboxes(book);

  editModal.hidden = false;
  editTitle.focus();
}

function closeEditModal() {
  editModal.hidden = true;
}

async function submitEdit(e) {
  e.preventDefault();

  const id = editId.value;
  const updates = {};

  const titleVal = editTitle.value.trim();
  const authorVal = editAuthor.value.trim();
  const genreVal = editGenre.value.trim();

  updates.title = titleVal || null;
  updates.author = authorVal || null;
  updates.genre = genreVal || null;
  updates.readStatus = editStatus.value;
  updates.format = editFormat.value || null;
  const seriesVal = editSeries.value.trim();
  updates.series = seriesVal || null;
  if (seriesVal && editSeriesNumber.value !== "") {
    const numVal = parseFloat(editSeriesNumber.value);
    if (isNaN(numVal) || numVal < 0 || numVal > 9999) {
      showToast("Series number must be between 0 and 9999", "error");
      return;
    }
    updates.seriesNumber = numVal;
  } else {
    updates.seriesNumber = null;
  }
  if (seriesVal) seriesNamesLoaded = false; // pick up a newly typed series next time
  if (
    (editStatus.value === "READING" || editStatus.value === "DNF") &&
    editProgress.value !== ""
  ) {
    const progressVal = parseInt(editProgress.value, 10);
    if (isNaN(progressVal) || progressVal < 0 || progressVal > 100) {
      showToast("Reading progress must be between 0 and 100", "error");
      return;
    }
    updates.readingProgress = progressVal;
  } else {
    updates.readingProgress = null;
  }

  const ratingVal = parseFloat(editRating.dataset.currentValue) || 0;
  if (ratingVal >= 0.5 && ratingVal <= 5) {
    updates.rating = ratingVal;
  }

  const reviewVal = editReview.value.trim();
  updates.review = reviewVal || null;

  const startedVal = document.getElementById("edit-started").value;
  const finishedVal = document.getElementById("edit-finished").value;
  updates.startedAt = startedVal || null;
  updates.finishedAt = finishedVal || null;
  updates.purchasedAt = document.getElementById("edit-purchased").value || null;

  try {
    const updated = await apiPut(`/books/${id}`, updates);
    closeEditModal();
    showToast("Book updated");
    await loadBooks();
    loadCurrentGoal();
  } catch (e) {
    showToast(e.message || "Failed to update", "error");
  }
}

// ---- Delete ----

// Deleting hides the book at once and offers "Undo"; the DELETE request is only sent
// when the undo window ends (or the page is closed), so a mis-click costs nothing.
const UNDO_DELETE_MS = 6000;

function deleteBook(bookId) {
  if (pendingDeletes.has(bookId)) return;
  const book = allBooks.find((b) => b.id === bookId);
  const name = book?.title || "Book";
  pendingDeletes.set(bookId, setTimeout(() => commitDelete(bookId), UNDO_DELETE_MS));
  refreshCurrentView();
  showToast(`Deleted "${name}"`, "success", {
    label: "Undo",
    onClick: () => undoDelete(bookId),
    duration: UNDO_DELETE_MS,
  });
}

function undoDelete(bookId) {
  if (!pendingDeletes.has(bookId)) return;
  clearTimeout(pendingDeletes.get(bookId));
  pendingDeletes.delete(bookId);
  refreshCurrentView();
}

async function commitDelete(bookId) {
  if (!pendingDeletes.has(bookId)) return;
  try {
    await apiDelete(`/books/${bookId}`);
    if (pollingTimers.has(bookId)) {
      clearInterval(pollingTimers.get(bookId));
      pollingTimers.delete(bookId);
    }
  } catch (e) {
    showToast("Failed to delete", "error");
  }
  pendingDeletes.delete(bookId);
  await loadBooks();
  loadCurrentGoal();
}

// Closing the page during the undo window still deletes, as the user asked
window.addEventListener("pagehide", () => {
  for (const bookId of pendingDeletes.keys()) {
    fetch(API + `/books/${bookId}`, { method: "DELETE", keepalive: true });
  }
});

function refreshCurrentView() {
  if (activeShelfId) {
    renderShelfView();
  } else {
    renderFilteredBooks();
    updateCounts(allBooks);
  }
}

// ---- Filter Tabs ----

function setFilter(status) {
  currentFilter = status;
  currentPage = 1;
  filterTabs.forEach((tab) => {
    tab.classList.toggle("active", tab.dataset.status === status);
  });
  refreshCurrentView();
}

// ---- ISBN Scanner (zbar-wasm) ----

let isScanning = false;
let activeStream = null;
let scannerTimeoutTimer = null;
let scannerHintTimer = null;
let isBulkMode = false;
let bulkScannedIds = [];
let bulkCooldownCode = null;

const cameraSelect = document.getElementById("camera-select");
const scannerTimeoutHint = document.getElementById("scanner-timeout-hint");
const scannerModalTitle = document.getElementById("scanner-modal-title");
const scannerBulkFooter = document.getElementById("scanner-bulk-footer");
const scannerBulkCount = document.getElementById("scanner-bulk-count");
const scannerDoneBtn = document.getElementById("scanner-done");
const bulkScanBtn = document.getElementById("bulk-scan-btn");

const SCANNER_CAMERA_KEY = "mybookshelf-camera-id";

async function enumerateCameras() {
  try {
    const devices = await navigator.mediaDevices.enumerateDevices();
    const cameras = devices.filter((d) => d.kind === "videoinput");
    if (cameras.length === 0) return [];

    cameraSelect.innerHTML = "";
    cameras.forEach((cam, i) => {
      const opt = document.createElement("option");
      opt.value = cam.deviceId;
      opt.textContent = cam.label || `Camera ${i + 1}`;
      cameraSelect.appendChild(opt);
    });

    // Restore last-used camera, or default to last in list (USB cams appear last)
    const saved = localStorage.getItem(SCANNER_CAMERA_KEY);
    const savedExists = cameras.some((c) => c.deviceId === saved);
    if (saved && savedExists) {
      cameraSelect.value = saved;
    } else {
      cameraSelect.value = cameras[cameras.length - 1].deviceId;
    }

    cameraSelect.hidden = cameras.length <= 1;
    return cameras;
  } catch (e) {
    cameraSelect.hidden = true;
    return [];
  }
}

function getVideoConstraints() {
  const deviceId = cameraSelect.value;
  const constraints = {
    width: { ideal: 1920 },
    height: { ideal: 1080 },
  };
  if (deviceId) {
    constraints.deviceId = { exact: deviceId };
  } else {
    constraints.facingMode = "environment";
  }
  constraints.focusMode = { ideal: "continuous" };
  constraints.torch = false;
  return constraints;
}

// ---- Image Processing Pipeline ----

const SCAN_WIDTH = 800;

let roiCanvas = null;
let roiCtx = null;

// Grab a downscaled grayscale snapshot from the center of the video (ROI).
function captureROI(video) {
  const vw = video.videoWidth,
    vh = video.videoHeight;
  const roiW = Math.floor(vw * 0.8);
  const roiH = Math.floor(vh * 0.5);
  const roiX = Math.floor((vw - roiW) / 2);
  const roiY = Math.floor((vh - roiH) / 2);

  const scale = Math.min(1, SCAN_WIDTH / roiW);
  const w = Math.floor(roiW * scale);
  const h = Math.floor(roiH * scale);

  if (!roiCanvas) {
    roiCanvas = document.createElement("canvas");
    roiCtx = roiCanvas.getContext("2d", { willReadFrequently: true });
  }
  roiCanvas.width = w;
  roiCanvas.height = h;
  roiCtx.drawImage(video, roiX, roiY, roiW, roiH, 0, 0, w, h);

  const imgData = roiCtx.getImageData(0, 0, w, h);
  const data = imgData.data;
  const gray = new Uint8Array(w * h);
  for (let i = 0, j = 0; i < data.length; i += 4, j++) {
    gray[j] = (data[i] * 77 + data[i + 1] * 150 + data[i + 2] * 29) >> 8;
  }
  return { gray, width: w, height: h };
}

// Unsharp mask — boosts edge contrast for slightly out-of-focus USB cams.
function unsharpMask(gray, w, h, amount) {
  const blurred = new Uint8Array(gray.length);
  for (let y = 1; y < h - 1; y++) {
    for (let x = 1; x < w - 1; x++) {
      let sum = 0;
      for (let dy = -1; dy <= 1; dy++) {
        for (let dx = -1; dx <= 1; dx++) {
          sum += gray[(y + dy) * w + (x + dx)];
        }
      }
      blurred[y * w + x] = (sum / 9) | 0;
    }
  }
  for (let i = 0; i < gray.length; i++) {
    gray[i] =
      Math.min(255, Math.max(0, gray[i] + amount * (gray[i] - blurred[i]))) | 0;
  }
}

// Global threshold — returns a new Uint8Array of thresholded grayscale values.
function globalThresholdGray(gray, w, h, fraction) {
  let min = 255,
    max = 0;
  for (let i = 0; i < gray.length; i++) {
    if (gray[i] < min) min = gray[i];
    if (gray[i] > max) max = gray[i];
  }
  const thresh = min + (max - min || 1) * fraction;
  const out = new Uint8Array(gray.length);
  for (let i = 0; i < gray.length; i++) {
    out[i] = gray[i] < thresh ? 0 : 255;
  }
  return out;
}

// Adaptive (local mean) thresholding — handles uneven lighting / glare hotspots.
function adaptiveThresholdGray(gray, w, h, blockSize, C) {
  const integral = new Float64Array((w + 1) * (h + 1));
  for (let y = 0; y < h; y++) {
    let rowSum = 0;
    for (let x = 0; x < w; x++) {
      rowSum += gray[y * w + x];
      integral[(y + 1) * (w + 1) + (x + 1)] =
        integral[y * (w + 1) + (x + 1)] + rowSum;
    }
  }

  const half = blockSize >> 1;
  const out = new Uint8Array(w * h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      const x1 = Math.max(0, x - half),
        y1 = Math.max(0, y - half);
      const x2 = Math.min(w - 1, x + half),
        y2 = Math.min(h - 1, y + half);
      const area = (x2 - x1 + 1) * (y2 - y1 + 1);
      const sum =
        integral[(y2 + 1) * (w + 1) + (x2 + 1)] -
        integral[y1 * (w + 1) + (x2 + 1)] -
        integral[(y2 + 1) * (w + 1) + x1] +
        integral[y1 * (w + 1) + x1];
      const mean = sum / area;
      out[y * w + x] = gray[y * w + x] < mean - C ? 0 : 255;
    }
  }
  return out;
}

// Convert a grayscale Uint8Array to ImageData for zbar-wasm.
function grayToImageData(gray, w, h) {
  const imgData = new ImageData(w, h);
  const data = imgData.data;
  for (let i = 0, j = 0; i < gray.length; i++, j += 4) {
    data[j] = data[j + 1] = data[j + 2] = gray[i];
    data[j + 3] = 255;
  }
  return imgData;
}

// Optimize camera hardware settings after stream starts.
async function optimizeCameraSettings(stream) {
  const track = stream.getVideoTracks()[0];
  try {
    const caps = track.getCapabilities();
    const settings = {};
    if (caps.focusMode?.includes("continuous"))
      settings.focusMode = "continuous";
    if (caps.exposureMode?.includes("continuous"))
      settings.exposureMode = "continuous";
    if (caps.exposureCompensation) {
      settings.exposureCompensation = Math.max(
        caps.exposureCompensation.min,
        -1.0,
      );
    }
    if (caps.whiteBalanceMode?.includes("continuous"))
      settings.whiteBalanceMode = "continuous";
    if (Object.keys(settings).length > 0) {
      await track.applyConstraints({ advanced: [settings] });
    }
  } catch (e) {
    /* not all cameras support all constraints */
  }
}

function startScannerTimeouts() {
  scannerTimeoutHint.hidden = true;
  scannerTimeoutHint.innerHTML = "";

  scannerHintTimer = setTimeout(() => {
    if (!isScanning) return;
    scannerTimeoutHint.textContent =
      "Having trouble? Tilt the book slightly to reduce glare, move closer, or try switching cameras.";
    scannerTimeoutHint.hidden = false;
  }, 15000);

  scannerTimeoutTimer = setTimeout(() => {
    if (!isScanning) return;
    scannerTimeoutHint.innerHTML =
      'Still no detection. <a id="scanner-type-manually">Type ISBN manually</a>';
    scannerTimeoutHint.hidden = false;
    document
      .getElementById("scanner-type-manually")
      ?.addEventListener("click", () => {
        closeScanner();
        isbnInput.focus();
      });
  }, 30000);
}

function clearScannerTimeouts() {
  if (scannerHintTimer) {
    clearTimeout(scannerHintTimer);
    scannerHintTimer = null;
  }
  if (scannerTimeoutTimer) {
    clearTimeout(scannerTimeoutTimer);
    scannerTimeoutTimer = null;
  }
  scannerTimeoutHint.hidden = true;
}

// Scan a single ImageData with zbar-wasm. Returns barcode string or null.
async function zbarScan(imageData) {
  const symbols = await zbarWasm.scanImageData(imageData);
  for (const sym of symbols) {
    const value = sym.decode();
    if (value) return value;
  }
  return null;
}

async function startZbarScanner() {
  const viewfinder = document.getElementById("scanner-viewfinder");

  let stream;
  try {
    stream = await navigator.mediaDevices.getUserMedia({
      video: getVideoConstraints(),
    });
  } catch (err) {
    isScanning = false;
    showScannerError(err);
    return;
  }

  activeStream = stream;
  await optimizeCameraSettings(stream);

  const video = document.createElement("video");
  video.srcObject = stream;
  video.setAttribute("playsinline", "true");
  video.play();
  viewfinder.innerHTML = "";
  viewfinder.appendChild(video);

  if (cameraSelect.value)
    localStorage.setItem(SCANNER_CAMERA_KEY, cameraSelect.value);

  let scanBusy = false;
  let lastScanTime = 0;
  const MIN_INTERVAL = 80; // ~12 fps

  function scanLoop(timestamp) {
    if (!isScanning) return;
    if (
      timestamp - lastScanTime >= MIN_INTERVAL &&
      video.readyState >= 2 &&
      !scanBusy
    ) {
      lastScanTime = timestamp;
      scanBusy = true;
      (async () => {
        try {
          const roi = captureROI(video);
          const { gray, width: w, height: h } = roi;

          // Pass 1: Raw grayscale (fastest — catches clean barcodes)
          let result = await zbarScan(grayToImageData(gray, w, h));
          if (result) {
            handleScanResult(result);
            scanBusy = false;
            return;
          }

          // Sharpen in-place for enhanced passes
          unsharpMask(gray, w, h, 1.0);

          // Pass 2: Multiple global thresholds
          for (const frac of [0.35, 0.5, 0.65]) {
            const thresholded = globalThresholdGray(gray, w, h, frac);
            result = await zbarScan(grayToImageData(thresholded, w, h));
            if (result) {
              handleScanResult(result);
              scanBusy = false;
              return;
            }
          }

          // Pass 3: Adaptive local threshold
          const adaptive = adaptiveThresholdGray(gray, w, h, 31, 10);
          result = await zbarScan(grayToImageData(adaptive, w, h));
          if (result) {
            handleScanResult(result);
            scanBusy = false;
            return;
          }
        } catch (e) {}
        scanBusy = false;
      })();
    }
    requestAnimationFrame(scanLoop);
  }
  requestAnimationFrame(scanLoop);
}

async function openScanner(bulk = false) {
  isBulkMode = bulk;
  bulkScannedIds = [];
  bulkCooldownCode = null;

  scannerModalTitle.textContent = bulk
    ? "Scan ISBN Barcodes"
    : "Scan ISBN Barcode";
  scannerBulkFooter.hidden = !bulk;
  scannerBulkCount.textContent = "0 books scanned";

  scannerError.hidden = true;
  scannerTimeoutHint.hidden = true;
  scannerModal.hidden = false;
  isScanning = true;

  // Need an initial getUserMedia to get labeled device list
  try {
    const tempStream = await navigator.mediaDevices.getUserMedia({
      video: true,
    });
    tempStream.getTracks().forEach((t) => t.stop());
  } catch (e) {
    // Permission denied — enumerateCameras will still work but labels may be empty
  }

  await enumerateCameras();
  startScannerTimeouts();

  const viewfinder = document.getElementById("scanner-viewfinder");
  viewfinder.classList.add("scanning");

  startZbarScanner();
}

function showScannerError(err) {
  const msg = String(err);
  if (msg.includes("NotAllowedError") || msg.includes("Permission")) {
    scannerError.textContent =
      "Camera permission denied. Please allow camera access in your browser settings.";
  } else if (
    msg.includes("NotFoundError") ||
    msg.includes("Requested device not found")
  ) {
    scannerError.textContent = "No camera found on this device.";
  } else {
    scannerError.textContent = "Could not start camera: " + msg;
  }
  scannerError.hidden = false;
}

function closeScanner() {
  isScanning = false;
  isBulkMode = false;
  bulkCooldownCode = null;
  clearScannerTimeouts();

  const viewfinder = document.getElementById("scanner-viewfinder");
  viewfinder.classList.remove("scanning");

  if (activeStream) {
    activeStream.getTracks().forEach((t) => t.stop());
    activeStream = null;
  }

  scannerModal.hidden = true;
  roiCanvas = null;
  roiCtx = null;
}

function stopCurrentCamera() {
  isScanning = false;
  if (activeStream) {
    activeStream.getTracks().forEach((t) => t.stop());
    activeStream = null;
  }
}

function handleScanResult(decodedText) {
  if (!isScanning) return;
  const code = decodedText.trim();

  if (isBulkMode) {
    // Ignore same barcode during cooldown to prevent re-triggering
    if (bulkCooldownCode === code) return;
    bulkCooldownCode = code;
    setTimeout(() => {
      if (bulkCooldownCode === code) bulkCooldownCode = null;
    }, 1500);
    bulkAddBook(code);
    return;
  }

  // Single mode — existing behaviour
  isScanning = false;
  closeScanner();
  onBarcodeScanned(code);
}

async function bulkAddBook(code) {
  if (!isBulkMode) return; // guard: Done may have been pressed while this was in-flight
  if (!isValidIsbn(code)) {
    showToast("Not a valid ISBN: " + code, "error");
    return;
  }

  // Check for duplicate — silent skip with distinct toast
  try {
    const resp = await fetch(API + "/books/isbn/" + code);
    if (resp.ok) {
      const existing = await resp.json();
      const label = existing.title || code;
      showToast(`Already in your library: "${label}"`, "info");
      return;
    }
  } catch (e) {
    /* network error — try to add anyway */
  }

  try {
    const book = await apiPost("/books", {
      isbn: code,
      readStatus: "WANT_TO_READ",
    });
    bulkScannedIds.push(book.id);

    // Update counter in modal
    scannerBulkCount.textContent = `${bulkScannedIds.length} book${bulkScannedIds.length !== 1 ? "s" : ""} scanned`;

    showToast("Added: " + code);

    // Reset timeout hints so the user gets the full window for the next book
    clearScannerTimeouts();
    startScannerTimeouts();

    if (!book.title) pollForEnrichment(book.id);
  } catch (e) {
    showToast(e.message || "Failed to add book", "error");
  }
}

async function doneBulkScan() {
  const idsToScroll = [...bulkScannedIds]; // capture before closeScanner clears
  closeScanner();

  if (idsToScroll.length === 0) return;

  if (activeShelfId) clearShelfFilter();
  if (currentFilter !== "all") setFilter("all");
  await loadBooks();

  // Scroll to the first newly added book
  const firstId = idsToScroll[0];
  const card = bookGrid.querySelector(`[data-id="${firstId}"]`);
  if (card) card.scrollIntoView({ behavior: "smooth", block: "center" });
}

async function onBarcodeScanned(code) {
  if (!isValidIsbn(code)) {
    showToast("Scanned barcode is not a valid ISBN", "error");
    return;
  }

  isbnInput.value = code;
  isbnError.hidden = true;

  // Check for existing copy
  try {
    const resp = await fetch(API + "/books/isbn/" + code);
    if (resp.ok) {
      const existing = await resp.json();
      const title = existing.title || code;
      if (!confirm(`You already have "${title}". Add another copy?`)) {
        return;
      }
    }
    addBook();
  } catch (e) {
    addBook();
  }
}

// Hide scan button if zbar-wasm is not available
if (typeof zbarWasm === "undefined") {
  scanBtn.style.display = "none";
  bulkScanBtn.style.display = "none";
}

// ---- Shelf Functions ----

// Render shelf tags (colored pills) on a book card
function renderShelfTags(book) {
  const shelves = book.shelves;
  if (!shelves || shelves.length === 0) return "";
  const maxVisible = 3;
  const visible = shelves.slice(0, maxVisible);
  const overflow = shelves.length - maxVisible;
  let html = '<div class="shelf-tags">';
  visible.forEach((s) => {
    html += `<button class="shelf-tag" data-shelf-id="${s.id}" type="button" title="${escapeHtml(s.name)}"><span class="shelf-tag-dot" style="background:${sanitizeColor(s.color)}"></span>${escapeHtml(s.name)}</button>`;
  });
  if (overflow > 0) {
    html += `<span class="shelf-tag-overflow" title="${shelves
      .slice(maxVisible)
      .map((s) => escapeHtml(s.name))
      .join(", ")}">+${overflow} more</span>`;
  }
  html += "</div>";
  return html;
}

// Load all shelves for sidebar
async function loadShelves() {
  try {
    const shelves = await apiGet("/shelves");
    allShelves = shelves;
    renderSidebar(shelves);
  } catch (e) {
    // Shelves API may not exist yet; fail silently
    console.error("Failed to load shelves:", e);
  }
}

// Render sidebar shelf cards
function renderSidebar(shelves) {
  shelfList.innerHTML = "";
  shelves.forEach((shelf) => {
    const card = renderShelfCard(shelf);
    shelfList.appendChild(card);
  });
}

// Single shelf card for sidebar
function renderShelfCard(shelf) {
  const card = document.createElement("div");
  card.className = "shelf-card" + (activeShelfId === shelf.id ? " active" : "");
  card.dataset.shelfId = shelf.id;
  card.setAttribute("draggable", "true");
  card.style.borderLeftColor = shelf.color;

  // Build collage from coverBookIds
  let collageHtml = "";
  const ids = shelf.coverBookIds || [];
  for (let i = 0; i < 4; i++) {
    if (i < ids.length) {
      collageHtml += `<img src="/books/${ids[i]}/cover" alt="" class="collage-img">`;
    } else {
      collageHtml += `<div class="collage-empty" style="background:${sanitizeColor(shelf.color)}"></div>`;
    }
  }

  const count = shelf.bookCount || 0;
  card.innerHTML = `
    <div class="shelf-collage">${collageHtml}</div>
    <div class="shelf-card-info">
      <div class="shelf-card-name" title="${escapeHtml(shelf.name)}">${escapeHtml(shelf.name)}</div>
      <div class="shelf-card-count">${count} book${count !== 1 ? "s" : ""}</div>
    </div>
  `;

  // Fallback for missing covers (attached here: the CSP blocks inline onerror attributes)
  card.querySelectorAll(".collage-img").forEach((img) => {
    img.addEventListener("error", () => {
      // Swap in the same tile used for empty slots; a src-less <img> still shows
      // the browser's broken-image icon.
      const tile = document.createElement("div");
      tile.className = "collage-empty";
      tile.style.background = sanitizeColor(shelf.color);
      img.replaceWith(tile);
    }, { once: true });
  });

  // Click to select shelf
  card.addEventListener("click", (e) => {
    if (e.defaultPrevented) return;
    selectShelf(shelf.id);
  });

  // Right-click context menu
  card.addEventListener("contextmenu", (e) => {
    e.preventDefault();
    openEditShelfModal(shelf);
  });

  // Setup as drop target for books
  initShelfDropTarget(card, shelf);

  // Setup shelf reorder drag
  initShelfReorderDrag(card, shelf);

  return card;
}

// Select a shelf — show its books
async function selectShelf(shelfId) {
  currentPage = 1;
  activeShelfId = shelfId;
  sidebarAllBooks.classList.remove("active");
  // Highlight in sidebar
  shelfList.querySelectorAll(".shelf-card").forEach((c) => {
    c.classList.toggle("active", c.dataset.shelfId === shelfId);
  });
  await loadShelfBooks(shelfId);
}

// Load and render books for a specific shelf
async function loadShelfBooks(shelfId) {
  try {
    activeShelfData = await apiGet(`/shelves/${shelfId}`);
    renderShelfView();
  } catch (e) {
    showToast("Failed to load shelf", "error");
  }
}

// Render the open shelf from its cached data, applying the current filters, search and sort.
// Filter/sort/group changes call this instead of renderFilteredBooks(), which would show
// the whole library and silently leave the shelf.
function renderShelfView() {
  const data = activeShelfData;
  if (!data) return;
  {
    const books = (data.books || []).filter((b) => !pendingDeletes.has(b.id));
    updateCounts(books); // tab counts describe the shelf being viewed
    renderViewHeading(books.length);
    // Apply current filters/search on top of shelf books
    let filtered = books;
    if (searchQuery) {
      const q = searchQuery.toLowerCase();
      filtered = filtered.filter(
        (b) =>
          (b.title && b.title.toLowerCase().includes(q)) ||
          (b.author && b.author.toLowerCase().includes(q)),
      );
    }
    if (currentSubjectFilter) {
      const sq = currentSubjectFilter.toLowerCase();
      filtered = filtered.filter(
        (b) => b.subjects && b.subjects.some((s) => s.toLowerCase() === sq),
      );
    }
    filtered = applyFormatSeriesFilters(filtered);
    if (currentFilter !== "all") {
      filtered = filtered.filter((b) => b.readStatus === currentFilter);
    }
    // Explicit sort choice wins; otherwise keep the shelf's own order
    renderBooks(getSortedBooks(filtered));
    const nav = document.getElementById("pagination-nav");
    if (nav) nav.style.display = "none"; // shelves are shown unpaginated
    renderShelfStats(data.stats, data.notes, data.name, data.color);
  }
}

// Clear shelf filter — back to all books
function clearShelfFilter() {
  currentPage = 1;
  activeShelfId = null;
  activeShelfData = null;
  sidebarAllBooks.classList.add("active");
  shelfList
    .querySelectorAll(".shelf-card")
    .forEach((c) => c.classList.remove("active"));
  shelfStatsBar.hidden = true;
  renderViewHeading(0);
  updateCounts(allBooks);
  renderFilteredBooks();
}

// Heading above the grid naming the shelf being viewed (hidden for "All Books")
function renderViewHeading(bookCount) {
  const heading = document.getElementById("view-heading");
  if (!activeShelfId || !activeShelfData) {
    heading.hidden = true;
    heading.innerHTML = "";
    return;
  }
  const color = sanitizeColor(activeShelfData.color) || "var(--gold)";
  heading.innerHTML = `
    <span class="view-heading-dot" style="background:${color}"></span>
    <h2 class="view-heading-name">${escapeHtml(activeShelfData.name || "Shelf")}</h2>
    <span class="view-heading-count">${bookCount} book${bookCount !== 1 ? "s" : ""}</span>
    <button type="button" class="view-heading-clear">Show all books</button>`;
  heading.querySelector(".view-heading-clear").addEventListener("click", clearShelfFilter);
  heading.hidden = false;
}

// Render shelf stats bar
function renderShelfStats(stats, notes, name, color) {
  if (!stats) {
    shelfStatsBar.hidden = true;
    return;
  }
  const dismissed =
    localStorage.getItem("bookshelf_stats_dismissed") === activeShelfId;
  if (dismissed) {
    shelfStatsBar.hidden = true;
    return;
  }

  const avgRating = stats.averageRating ? stats.averageRating.toFixed(1) : "0";
  const totalPages = stats.totalPages ? stats.totalPages.toLocaleString() : "0";
  const genres = stats.genreBreakdown || {};
  const genreEntries = Object.entries(genres).sort((a, b) => b[1] - a[1]);
  const maxGenreCount = genreEntries.length > 0 ? genreEntries[0][1] : 1;

  let genreBarsHtml = "";
  if (genreEntries.length > 0) {
    genreBarsHtml = '<div class="stats-genres">';
    genreEntries.forEach(([genre, count]) => {
      const pct = Math.max(10, (count / maxGenreCount) * 100);
      genreBarsHtml += `<div class="stats-genre-row"><span class="stats-genre-label">${escapeHtml(genre)}</span><div class="stats-genre-bar"><div class="stats-genre-fill" style="width:${pct}%;background:${sanitizeColor(color) || "var(--gold)"}"></div></div><span class="stats-genre-count">${count}</span></div>`;
    });
    genreBarsHtml += "</div>";
  }

  let notesHtml = "";
  if (notes) {
    notesHtml = `<div class="stats-notes"><em>${escapeHtml(notes)}</em></div>`;
  }

  shelfStatsBar.innerHTML = `
    <div class="stats-top-row">
      <span class="stats-item">${stats.bookCount} book${stats.bookCount !== 1 ? "s" : ""}</span>
      <span class="stats-item stats-divider">|</span>
      <span class="stats-item">${avgRating} avg rating</span>
      <span class="stats-item stats-divider">|</span>
      <span class="stats-item">${totalPages} pages</span>
      <button class="stats-dismiss" title="Hide stats" aria-label="Dismiss stats bar">&times;</button>
    </div>
    ${genreBarsHtml}
    ${notesHtml}
  `;
  shelfStatsBar.hidden = false;

  shelfStatsBar
    .querySelector(".stats-dismiss")
    .addEventListener("click", () => {
      localStorage.setItem("bookshelf_stats_dismissed", activeShelfId);
      shelfStatsBar.hidden = true;
    });
}

// Toggle sidebar collapse
function toggleSidebar() {
  const collapsed = shelfSidebar.classList.toggle("collapsed");
  localStorage.setItem("bookshelf_sidebar_collapsed", collapsed ? "1" : "0");
  sidebarToggle.innerHTML = collapsed ? "&#x25B6;" : "&#x25C0;";
  sidebarToggle.title = collapsed ? "Expand sidebar" : "Collapse sidebar";
}

// Restore sidebar state from localStorage
function restoreSidebarState() {
  if (localStorage.getItem("bookshelf_sidebar_collapsed") === "1") {
    shelfSidebar.classList.add("collapsed");
    sidebarToggle.innerHTML = "&#x25B6;";
    sidebarToggle.title = "Expand sidebar";
  }
}

// ---- Shelf CRUD ----

async function createShelf(data) {
  try {
    const shelf = await apiPost("/shelves", data);
    showToast(`Shelf "${shelf.name}" created`);
    await loadShelves();
    return shelf;
  } catch (e) {
    showToast(e.message || "Failed to create shelf", "error");
    return null;
  }
}

async function updateShelf(id, data) {
  try {
    const shelf = await apiPut(`/shelves/${id}`, data);
    showToast(`Shelf "${shelf.name}" updated`);
    await loadShelves();
    if (activeShelfId === id) {
      await loadShelfBooks(id);
    }
    return shelf;
  } catch (e) {
    showToast(e.message || "Failed to update shelf", "error");
    return null;
  }
}

async function deleteShelf(id) {
  const shelf = allShelves.find((s) => s.id === id);
  const name = shelf ? shelf.name : "this shelf";
  if (!confirm(`Delete shelf "${name}"? Books won't be deleted.`)) return;
  try {
    await apiDelete(`/shelves/${id}`);
    showToast(`Shelf "${name}" deleted`);
    if (activeShelfId === id) {
      clearShelfFilter();
    }
    await loadShelves();
    // Refresh books to update shelf tags
    const books = await apiGet("/books");
    allBooks = books;
    if (!activeShelfId) renderFilteredBooks();
  } catch (e) {
    showToast(e.message || "Failed to delete shelf", "error");
  }
}

// ---- Shelf Membership ----

async function addBookToShelf(shelfId, bookId) {
  try {
    const resp = await fetch(API + `/shelves/${shelfId}/books`, {
      method: "POST",
      headers: jsonHeaders(),
      body: JSON.stringify({ bookId }),
    });
    if (resp.status === 409) {
      const shelf = allShelves.find((s) => s.id === shelfId);
      showToast(`Already on "${shelf ? shelf.name : "shelf"}"`, "info");
      return false;
    }
    if (!resp.ok) {
      const err = await resp.json().catch(() => ({}));
      throw new Error(err.error || `Failed: ${resp.status}`);
    }
    const shelf = allShelves.find((s) => s.id === shelfId);
    const book = allBooks.find((b) => b.id === bookId);
    showToast(
      `Added "${book ? book.title || "book" : "book"}" to "${shelf ? shelf.name : "shelf"}"`,
    );
    // Refresh data
    await loadShelves();
    const books = await apiGet("/books");
    allBooks = books;
    if (activeShelfId) {
      await loadShelfBooks(activeShelfId);
    } else {
      renderFilteredBooks();
    }
    return true;
  } catch (e) {
    showToast(e.message || "Failed to add book to shelf", "error");
    return false;
  }
}

async function removeBookFromShelf(shelfId, bookId) {
  try {
    await apiDelete(`/shelves/${shelfId}/books/${bookId}`);
    await loadShelves();
    const books = await apiGet("/books");
    allBooks = books;
    if (activeShelfId) {
      await loadShelfBooks(activeShelfId);
    } else {
      renderFilteredBooks();
    }
    return true;
  } catch (e) {
    showToast(e.message || "Failed to remove book from shelf", "error");
    return false;
  }
}

// ---- Shelf Ordering ----

async function reorderShelves(shelfIds) {
  try {
    await apiPut("/shelves/reorder", { order: shelfIds });
    await loadShelves();
  } catch (e) {
    showToast("Failed to reorder shelves", "error");
    await loadShelves();
  }
}

async function reorderShelfBooks(shelfId, bookIds) {
  try {
    await apiPut(`/shelves/${shelfId}/books/reorder`, { order: bookIds });
    if (activeShelfId === shelfId) await loadShelfBooks(shelfId);
  } catch (e) {
    showToast("Failed to reorder books", "error");
  }
}

// ---- Shelf Modal ----

let selectedShelfColor = SHELF_COLORS[0].hex;
let customShelfColor = null;

function renderColorPicker(selectedColor) {
  shelfColorPicker.innerHTML = "";
  selectedShelfColor = selectedColor || SHELF_COLORS[0].hex;
  customShelfColor = null;

  SHELF_COLORS.forEach((c) => {
    const circle = document.createElement("button");
    circle.type = "button";
    circle.className =
      "color-swatch" +
      (c.hex.toLowerCase() === selectedColor?.toLowerCase() ? " selected" : "");
    circle.style.background = c.hex;
    circle.title = c.name;
    circle.dataset.color = c.hex;
    circle.addEventListener("click", () => {
      selectedShelfColor = c.hex;
      customShelfColor = null;
      shelfColorPicker
        .querySelectorAll(".color-swatch")
        .forEach((s) => s.classList.remove("selected"));
      circle.classList.add("selected");
      // Remove custom swatch selection
      const customSwatch = shelfColorPicker.querySelector(
        ".color-swatch-custom",
      );
      if (customSwatch) customSwatch.classList.remove("selected");
    });
    shelfColorPicker.appendChild(circle);
  });

  // Check if selected color is a preset
  const isPreset = SHELF_COLORS.some(
    (c) => c.hex.toLowerCase() === selectedColor?.toLowerCase(),
  );

  // Custom color button
  const customBtn = document.createElement("button");
  customBtn.type = "button";
  customBtn.className = "color-swatch-custom-btn";
  customBtn.textContent = "Custom";
  const hiddenInput = document.createElement("input");
  hiddenInput.type = "color";
  hiddenInput.className = "color-input-hidden";
  hiddenInput.value = selectedColor || SHELF_COLORS[0].hex;

  customBtn.addEventListener("click", () => hiddenInput.click());
  hiddenInput.addEventListener("input", (e) => {
    const hex = e.target.value;
    selectedShelfColor = hex;
    customShelfColor = hex;
    shelfColorPicker
      .querySelectorAll(".color-swatch")
      .forEach((s) => s.classList.remove("selected"));
    // Show custom swatch
    let customSwatch = shelfColorPicker.querySelector(".color-swatch-custom");
    if (!customSwatch) {
      customSwatch = document.createElement("span");
      customSwatch.className = "color-swatch color-swatch-custom selected";
      shelfColorPicker.insertBefore(customSwatch, customBtn);
    }
    customSwatch.style.background = hex;
    customSwatch.classList.add("selected");
  });

  shelfColorPicker.appendChild(customBtn);
  shelfColorPicker.appendChild(hiddenInput);

  // If not a preset color, show it as custom
  if (selectedColor && !isPreset) {
    customShelfColor = selectedColor;
    selectedShelfColor = selectedColor;
    const customSwatch = document.createElement("span");
    customSwatch.className = "color-swatch color-swatch-custom selected";
    customSwatch.style.background = selectedColor;
    shelfColorPicker.insertBefore(customSwatch, customBtn);
    hiddenInput.value = selectedColor;
  }
}

function openCreateShelfModal() {
  shelfEditId.value = "";
  shelfNameInput.value = "";
  shelfDescInput.value = "";
  shelfNotesInput.value = "";
  shelfNotesGroup.hidden = true;
  shelfSortGroup.hidden = true;
  shelfDeleteBtn.hidden = true;
  shelfModalTitle.textContent = "Create Shelf";
  shelfSaveBtn.textContent = "Create Shelf";
  renderColorPicker(SHELF_COLORS[0].hex);
  shelfModal.hidden = false;
  shelfNameInput.focus();
}

function openEditShelfModal(shelf) {
  shelfEditId.value = shelf.id;
  shelfNameInput.value = shelf.name || "";
  shelfDescInput.value = shelf.description || "";
  shelfNotesInput.value = shelf.notes || "";
  shelfNotesGroup.hidden = false;
  shelfSortGroup.hidden = false;
  shelfDeleteBtn.hidden = false;
  shelfModalTitle.textContent = "Edit Shelf";
  shelfSaveBtn.textContent = "Save";
  renderColorPicker(shelf.color);

  // Set sort select
  const sortVal =
    (shelf.sortField || "custom") + "," + (shelf.sortDirection || "asc");
  shelfSortSelect.value = sortVal;

  shelfModal.hidden = false;
  shelfNameInput.focus();
}

function closeShelfModal() {
  shelfModal.hidden = true;
}

async function submitShelfForm(e) {
  e.preventDefault();
  const name = shelfNameInput.value.trim();
  if (!name) {
    showToast("Shelf name is required", "error");
    return;
  }

  const data = {
    name,
    description: shelfDescInput.value.trim() || null,
    color: selectedShelfColor,
  };

  const id = shelfEditId.value;
  if (id) {
    // Edit mode
    data.notes = shelfNotesInput.value.trim() || null;
    const [sortField, sortDirection] = shelfSortSelect.value.split(",");
    data.sortField = sortField;
    data.sortDirection = sortDirection;
    await updateShelf(id, data);
  } else {
    // Create mode
    await createShelf(data);
  }
  closeShelfModal();
}

// ---- Book Edit Modal Shelf Checkboxes ----

function populateBookShelfCheckboxes(book) {
  bookShelvesCheckboxes.innerHTML = "";
  if (allShelves.length === 0) {
    bookShelvesCheckboxes.innerHTML =
      '<span class="shelf-cb-empty">No shelves yet</span>';
    return;
  }
  const bookShelfIds = (book.shelves || []).map((s) => s.id);
  allShelves.forEach((shelf) => {
    const isOn = bookShelfIds.includes(shelf.id);
    const label = document.createElement("label");
    label.className = "shelf-cb-label";
    label.innerHTML = `<input type="checkbox" class="shelf-cb" data-shelf-id="${shelf.id}" data-book-id="${book.id}" ${isOn ? "checked" : ""}><span class="shelf-cb-dot" style="background:${sanitizeColor(shelf.color)}"></span>${escapeHtml(shelf.name)}`;
    bookShelvesCheckboxes.appendChild(label);
  });

  // Add "new shelf" link
  const newLink = document.createElement("button");
  newLink.type = "button";
  newLink.className = "shelf-cb-new";
  newLink.textContent = "+ New shelf...";
  newLink.addEventListener("click", () => {
    closeEditModal();
    openCreateShelfModal();
  });
  bookShelvesCheckboxes.appendChild(newLink);

  // Handle checkbox changes (use event replacement to avoid accumulation)
  const handler = async (e) => {
    const cb = e.target.closest(".shelf-cb");
    if (!cb) return;
    const shelfId = cb.dataset.shelfId;
    const bookId = cb.dataset.bookId;
    if (cb.checked) {
      await addBookToShelf(shelfId, bookId);
    } else {
      await removeBookFromShelf(shelfId, bookId);
    }
  };
  if (bookShelvesCheckboxes._shelfChangeHandler) {
    bookShelvesCheckboxes.removeEventListener("change", bookShelvesCheckboxes._shelfChangeHandler);
  }
  bookShelvesCheckboxes._shelfChangeHandler = handler;
  bookShelvesCheckboxes.addEventListener("change", handler);
}

// ---- Drag and Drop ----

const prefersReducedMotion = window.matchMedia(
  "(prefers-reduced-motion: reduce)",
).matches;

function initBookDrag(cardEl, book) {
  cardEl.addEventListener("dragstart", (e) => {
    e.dataTransfer.setData("text/plain", book.id);
    e.dataTransfer.effectAllowed = "copy";
    if (!prefersReducedMotion) {
      cardEl.classList.add("dragging");
    }
  });
  cardEl.addEventListener("dragend", () => {
    cardEl.classList.remove("dragging");
  });
}

function initShelfDropTarget(cardEl, shelf) {
  cardEl.addEventListener("dragover", (e) => {
    e.preventDefault();
    e.dataTransfer.dropEffect = "copy";
    cardEl.classList.add("drop-target");
  });
  cardEl.addEventListener("dragleave", () => {
    cardEl.classList.remove("drop-target");
  });
  cardEl.addEventListener("drop", async (e) => {
    e.preventDefault();
    cardEl.classList.remove("drop-target");
    const bookId = e.dataTransfer.getData("text/plain");
    if (!bookId) return;
    await addBookToShelf(shelf.id, bookId);
  });
}

// Shelf reorder via drag in sidebar
function initShelfReorderDrag(cardEl, shelf) {
  let draggedShelfId = null;

  cardEl.addEventListener("dragstart", (e) => {
    // Only reorder if dragging from sidebar (not a book card drag)
    if (e.target !== cardEl) return;
    draggedShelfId = shelf.id;
    e.dataTransfer.setData("application/x-shelf-id", shelf.id);
    e.dataTransfer.effectAllowed = "move";
    if (!prefersReducedMotion) {
      cardEl.classList.add("shelf-dragging");
    }
  });

  cardEl.addEventListener("dragover", (e) => {
    // Accept shelf reorder drops
    if (e.dataTransfer.types.includes("application/x-shelf-id")) {
      e.preventDefault();
      e.dataTransfer.dropEffect = "move";
      cardEl.classList.add("shelf-reorder-target");
    }
  });

  cardEl.addEventListener("dragleave", () => {
    cardEl.classList.remove("shelf-reorder-target");
  });

  cardEl.addEventListener("drop", (e) => {
    const srcShelfId = e.dataTransfer.getData("application/x-shelf-id");
    cardEl.classList.remove("shelf-reorder-target");
    if (!srcShelfId || srcShelfId === shelf.id) return;
    e.preventDefault();

    // Compute new order
    const currentIds = allShelves.map((s) => s.id);
    const srcIdx = currentIds.indexOf(srcShelfId);
    const destIdx = currentIds.indexOf(shelf.id);
    if (srcIdx === -1 || destIdx === -1) return;
    currentIds.splice(srcIdx, 1);
    currentIds.splice(destIdx, 0, srcShelfId);
    reorderShelves(currentIds);
  });

  cardEl.addEventListener("dragend", () => {
    cardEl.classList.remove("shelf-dragging");
  });
}

// ---- Event Listeners ----

// Scanner
scanBtn.addEventListener("click", () => openScanner());
bulkScanBtn.addEventListener("click", () => openScanner(true));
scannerDoneBtn.addEventListener("click", doneBulkScan);
scannerClose.addEventListener("click", closeScanner);
scannerModal.addEventListener("click", (e) => {
  if (e.target === scannerModal) closeScanner();
});
cameraSelect.addEventListener("change", () => {
  if (!isScanning && scannerModal.hidden) return;
  stopCurrentCamera();
  isScanning = true;
  clearScannerTimeouts();
  startScannerTimeouts();
  const viewfinder = document.getElementById("scanner-viewfinder");
  viewfinder.innerHTML = "";
  viewfinder.classList.add("scanning");
  startZbarScanner();
});

// Add book
addBtn.addEventListener("click", addBook);
isbnInput.addEventListener("keydown", (e) => {
  if (e.key === "Enter") {
    e.preventDefault();
    addBook();
  }
});
// Clear the error once the user edits the ISBN. This listens to "input", not "keydown":
// clearing on keydown also fired for Enter and hid the error addBook() had just shown.
isbnInput.addEventListener("input", () => {
  isbnError.hidden = true;
});

// Search bar — debounced to avoid re-rendering on every keystroke
let searchDebounceTimer;
searchInput.addEventListener("input", () => {
  clearTimeout(searchDebounceTimer);
  searchDebounceTimer = setTimeout(() => {
    searchQuery = searchInput.value.trim();
    currentPage = 1;
    refreshCurrentView();
  }, 300);
});

// Filter tabs
filterTabs.forEach((tab) => {
  tab.addEventListener("click", () => setFilter(tab.dataset.status));
});

// Group by author toggle
groupToggle.addEventListener("click", () => {
  groupByAuthor = !groupByAuthor;
  if (groupByAuthor) groupBySeries = false;
  groupToggle.classList.toggle("active", groupByAuthor);
  groupSeriesToggle.classList.toggle("active", groupBySeries);
  lastGroupedColumns = gridColumnCount();
  currentPage = 1;
  refreshCurrentView();
});

// Group by series toggle (exclusive with group by author)
groupSeriesToggle.addEventListener("click", () => {
  groupBySeries = !groupBySeries;
  if (groupBySeries) groupByAuthor = false;
  groupToggle.classList.toggle("active", groupByAuthor);
  groupSeriesToggle.classList.toggle("active", groupBySeries);
  lastGroupedColumns = gridColumnCount();
  currentPage = 1;
  refreshCurrentView();
});

// Format filter
formatFilter.addEventListener("change", () => {
  currentFormat = formatFilter.value;
  currentPage = 1;
  refreshCurrentView();
});

// Clear series filter
document.getElementById("clear-series-filter").addEventListener("click", () => {
  setSeriesFilter("");
});

// Sort select
sortSelect.addEventListener("change", () => {
  currentSort = sortSelect.value;
  currentPage = 1;
  refreshCurrentView();
});

// Refresh Library
refreshBtn.addEventListener("click", async () => {
  refreshBtn.disabled = true;
  refreshBtn.textContent = "Refreshing...";
  try {
    const resp = await fetch(API + "/books/re-enrich", { method: "POST", headers: jsonHeaders() });
    if (!resp.ok) throw new Error("Request failed");
    const data = await resp.json();
    const count = data.queued || 0;
    if (count === 0) {
      showToast("No books with ISBNs to refresh");
    } else {
      showToast(`Refreshing ${count} book${count > 1 ? "s" : ""}...`);

      // Show per-book "Refreshing: X..." toasts timed to match server processing (~3 s each)
      const booksToRefresh = allBooks
        .filter((b) => b.isbn)
        .sort((a, b) => (!a.title ? -1 : !b.title ? 1 : 0)); // null-title books first
      booksToRefresh.forEach((book, i) => {
        setTimeout(
          () => showToast(`Refreshing: ${book.title || book.isbn}...`, "info"),
          i * 3000,
        );
      });

      // Poll for updates without re-rendering the whole page
      const totalTime = Math.max(10000, count * 4000);
      let elapsed = 0;
      let updatedCount = 0;
      const pollInterval = setInterval(async () => {
        elapsed += 4000;
        try {
          const freshBooks = await apiGet("/books");
          for (const fresh of freshBooks) {
            const cached = allBooks.find((b) => b.id === fresh.id);
            if (!cached) continue;
            const changed =
              fresh.title !== cached.title ||
              fresh.author !== cached.author ||
              fresh.coverUrl !== cached.coverUrl ||
              fresh.publisher !== cached.publisher ||
              fresh.genre !== cached.genre;
            if (changed) {
              updateCardInPlace(fresh);
              updatedCount++;
              const name = fresh.title || fresh.isbn || "Book";
              showToast(`Updated: ${name}`);
            }
          }
          allBooks = freshBooks;
          if (!activeShelfId) updateCounts(freshBooks);
        } catch (e) {
          /* ignore polling errors */
        }
        if (elapsed >= totalTime) {
          clearInterval(pollInterval);
          showToast(
            `Refresh complete — ${updatedCount} book${updatedCount !== 1 ? "s" : ""} updated`,
          );
        }
      }, 4000);
    }
  } catch (e) {
    showToast("Failed to refresh library", "error");
  } finally {
    // Re-enable after a short delay to prevent double-clicks
    setTimeout(() => {
      refreshBtn.disabled = false;
      refreshBtn.textContent = "Refresh Library";
    }, 5000);
  }
});

// Book grid event delegation
bookGrid.addEventListener("click", (e) => {
  const editBtn = e.target.closest(".btn-edit");
  if (editBtn) {
    openEditModal(editBtn.dataset.id);
    return;
  }

  const deleteBtn = e.target.closest(".btn-delete");
  if (deleteBtn) {
    deleteBook(deleteBtn.dataset.id);
    return;
  }

  const reviewToggle = e.target.closest(".review-toggle");
  if (reviewToggle) {
    const reviewDiv = document.getElementById(`review-${reviewToggle.dataset.id}`);
    if (reviewDiv) {
      reviewDiv.hidden = !reviewDiv.hidden;
      reviewToggle.classList.toggle("expanded", !reviewDiv.hidden);
    }
    return;
  }

  const starBtn = e.target.closest(".book-stars .star");
  if (starBtn) {
    const rating = getStarRatingFromEvent(e);
    if (rating !== null) handleStarClick(starBtn.dataset.book, rating);
    return;
  }

  const seriesLink = e.target.closest(".book-series");
  if (seriesLink) {
    e.preventDefault();
    setSeriesFilter(seriesLink.dataset.series);
    return;
  }

  const subjectTag = e.target.closest(".subject-tag");
  if (subjectTag) {
    const subject = subjectTag.dataset.subject;
    if (
      currentSubjectFilter &&
      currentSubjectFilter.toLowerCase() === subject.toLowerCase()
    ) {
      currentSubjectFilter = "";
    } else {
      currentSubjectFilter = subject;
    }
    currentPage = 1;
    refreshCurrentView();
    return;
  }

  const shelfTag = e.target.closest(".shelf-tag");
  if (shelfTag) {
    const shelfId = shelfTag.dataset.shelfId;
    if (shelfId) selectShelf(shelfId);
    return;
  }
});

// Modal
modalClose.addEventListener("click", closeEditModal);
modalCancel.addEventListener("click", closeEditModal);
editModal.addEventListener("click", (e) => {
  if (e.target === editModal) closeEditModal();
});
editForm.addEventListener("submit", submitEdit);

// Show/hide progress group based on reading status
editStatus.addEventListener("change", () => {
  progressGroup.hidden =
    editStatus.value !== "READING" && editStatus.value !== "DNF";
});

// Star picker in modal
editRating.addEventListener("click", (e) => {
  const rating = getStarRatingFromEvent(e);
  if (rating === null) return;

  editRating.dataset.currentValue = rating;
  editRating.querySelectorAll(".star").forEach((s) => {
    const sv = parseInt(s.dataset.value);
    const isFull = rating >= sv;
    const isHalf = !isFull && rating >= sv - 0.5;
    s.classList.toggle("filled", isFull);
    s.classList.toggle("half-filled", isHalf);
  });
});

// ---- Toolbar "More" menu ----
// Positioned with position:fixed because the filter bar scrolls horizontally (overflow-x),
// which would clip an absolutely positioned dropdown.
const toolbarMenuBtn = document.getElementById("toolbar-menu-btn");
const toolbarMenu = document.getElementById("toolbar-menu");

function openToolbarMenu() {
  const r = toolbarMenuBtn.getBoundingClientRect();
  toolbarMenu.style.top = `${r.bottom + 6}px`;
  toolbarMenu.style.right = `${Math.max(8, document.documentElement.clientWidth - r.right)}px`;
  toolbarMenu.hidden = false;
  toolbarMenuBtn.setAttribute("aria-expanded", "true");
  toolbarMenu.querySelector(".toolbar-menu-item:not([style*='display: none'])")?.focus();
}

function closeToolbarMenu() {
  if (toolbarMenu.hidden) return;
  toolbarMenu.hidden = true;
  toolbarMenuBtn.setAttribute("aria-expanded", "false");
}

toolbarMenuBtn.addEventListener("click", (e) => {
  e.stopPropagation();
  if (toolbarMenu.hidden) openToolbarMenu();
  else closeToolbarMenu();
});
toolbarMenu.addEventListener("click", (e) => {
  if (e.target.closest(".toolbar-menu-item")) closeToolbarMenu();
});
document.addEventListener("click", (e) => {
  if (!toolbarMenu.hidden && !toolbarMenu.contains(e.target)) closeToolbarMenu();
});
window.addEventListener("resize", closeToolbarMenu);
document.querySelector(".filter-bar")?.addEventListener("scroll", closeToolbarMenu, true);
toolbarMenu.addEventListener("keydown", (e) => {
  if (e.key !== "ArrowDown" && e.key !== "ArrowUp") return;
  e.preventDefault();
  const items = [...toolbarMenu.querySelectorAll(".toolbar-menu-item")].filter((el) => el.style.display !== "none");
  const i = items.indexOf(document.activeElement);
  const next = e.key === "ArrowDown" ? (i + 1) % items.length : (i - 1 + items.length) % items.length;
  items[next]?.focus();
});

// Escape key closes menus and modals
document.addEventListener("keydown", (e) => {
  if (e.key === "Escape") {
    if (!toolbarMenu.hidden) {
      closeToolbarMenu();
      toolbarMenuBtn.focus();
    } else if (!shelfModal.hidden) closeShelfModal();
    else if (!scannerModal.hidden) closeScanner();
    else if (!editModal.hidden) closeEditModal();
    else if (!document.getElementById("series-edit-dialog").hidden) closeSeriesEdit();
    else if (!document.getElementById("series-book-dialog").hidden) closeSeriesBookDialog();
    else if (!document.getElementById("stats-panel").hidden) toggleStats();
    else if (!document.getElementById("series-panel").hidden) toggleSeries();
    else if (!document.getElementById("suggestions-panel").hidden) toggleSuggestions();
  }
});

// Clear subject tag filter
document.getElementById("clear-tag-filter").addEventListener("click", () => {
  currentSubjectFilter = "";
  currentPage = 1;
  refreshCurrentView();
});

// ---- Shelf Event Listeners ----

sidebarAllBooks.addEventListener("click", clearShelfFilter);
newShelfBtn.addEventListener("click", openCreateShelfModal);
sidebarToggle.addEventListener("click", toggleSidebar);

shelfForm.addEventListener("submit", submitShelfForm);
shelfModalClose.addEventListener("click", closeShelfModal);
shelfModalCancel.addEventListener("click", closeShelfModal);
shelfModal.addEventListener("click", (e) => {
  if (e.target === shelfModal) closeShelfModal();
});
shelfDeleteBtn.addEventListener("click", () => {
  const id = shelfEditId.value;
  if (id) {
    closeShelfModal();
    deleteShelf(id);
  }
});

// ---- Reading Goals ----

let currentGoal = null;

async function loadCurrentGoal() {
  const year = new Date().getFullYear();
  try {
    const res = await fetch(`${API}/goals/${year}`);
    if (res.ok) {
      currentGoal = await res.json();
      renderGoalWidget(currentGoal);
    } else {
      currentGoal = null;
      document.getElementById("goal-widget").hidden = true;
      const prompt = document.getElementById("goal-prompt");
      prompt.hidden = false;
      document.getElementById("goal-prompt-year").textContent = year;
    }
  } catch {
    currentGoal = null;
  }
}

function renderGoalWidget(goal) {
  const widget = document.getElementById("goal-widget");
  const prompt = document.getElementById("goal-prompt");
  widget.hidden = false;
  prompt.hidden = true;
  document.getElementById("goal-label").textContent = `${goal.year} Reading Goal`;
  document.getElementById("goal-fill").style.width = goal.percentage + "%";
  document.getElementById("goal-count").textContent = `${goal.progress} / ${goal.target} books`;
  const paceEl = document.getElementById("goal-pace");
  if (goal.onPace) {
    const delta = goal.paceDelta;
    paceEl.textContent = delta > 0 ? `${delta} ahead` : "On pace";
    paceEl.className = "goal-pace on-pace";
  } else {
    paceEl.textContent = `${Math.abs(goal.paceDelta)} behind`;
    paceEl.className = "goal-pace behind";
  }
}

function openGoalModal(isEdit) {
  const year = new Date().getFullYear();
  document.getElementById("goal-year").value = isEdit && currentGoal ? currentGoal.year : year;
  document.getElementById("goal-target").value = isEdit && currentGoal ? currentGoal.target : "";
  document.getElementById("goal-year").disabled = isEdit;
  document.getElementById("goal-delete-btn").hidden = !isEdit;
  document.getElementById("goal-modal-title").textContent = isEdit ? "Edit Goal" : "Set Reading Goal";
  document.getElementById("goal-modal").hidden = false;
}

function closeGoalModal() {
  document.getElementById("goal-modal").hidden = true;
}

document.getElementById("goal-edit-btn").addEventListener("click", () => openGoalModal(true));
document.getElementById("goal-set-btn").addEventListener("click", () => openGoalModal(false));
document.getElementById("goal-close").addEventListener("click", closeGoalModal);
document.getElementById("goal-cancel").addEventListener("click", closeGoalModal);

document.getElementById("goal-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const year = parseInt(document.getElementById("goal-year").value);
  const target = parseInt(document.getElementById("goal-target").value);
  if (!year || !target || target < 1) {
    showToast("Please enter a valid target", "error");
    return;
  }
  try {
    const isEdit = currentGoal && currentGoal.year === year;
    const url = isEdit ? `${API}/goals/${year}` : `${API}/goals`;
    const method = isEdit ? "PUT" : "POST";
    const body = isEdit ? { target } : { year, target };
    const res = await fetch(url, {
      method,
      headers: jsonHeaders(),
      body: JSON.stringify(body),
    });
    if (!res.ok) {
      const err = await res.text();
      showToast(err || "Failed to save goal", "error");
      return;
    }
    closeGoalModal();
    showToast(isEdit ? "Goal updated" : "Goal set!");
    await loadCurrentGoal();
  } catch {
    showToast("Failed to save goal", "error");
  }
});

document.getElementById("goal-delete-btn").addEventListener("click", async () => {
  if (!currentGoal) return;
  if (!confirm("Delete this reading goal?")) return;
  try {
    await fetch(`${API}/goals/${currentGoal.year}`, { method: "DELETE", headers: jsonHeaders() });
    closeGoalModal();
    showToast("Goal deleted");
    await loadCurrentGoal();
  } catch {
    showToast("Failed to delete goal", "error");
  }
});

// ---- CSV Export/Import ----

document.getElementById("export-btn")?.addEventListener("click", async () => {
  try {
    const resp = await fetch(API + "/books/export", {
      headers: jsonHeaders()
    });
    if (resp.status === 401) { handleAuthExpired(); return; }
    const blob = await resp.blob();
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = "mybookshelf-export.csv";
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(url);
    showToast("Library exported");
  } catch {
    showToast("Export failed", "error");
  }
});

const importFileInput = document.getElementById("import-file");
document.getElementById("import-btn")?.addEventListener("click", () => {
  if (importFileInput) importFileInput.click();
});

importFileInput?.addEventListener("change", async (e) => {
  const file = e.target.files[0];
  if (!file) return;
  importFileInput.value = "";
  try {
    const text = await file.text();
    const resp = await fetch(API + "/books/import", {
      method: "POST",
      headers: { ...jsonHeaders(), "Content-Type": "text/csv" },
      body: text
    });
    if (resp.status === 401) { handleAuthExpired(); return; }
    const data = await resp.json();
    if (resp.ok) {
      showImportResults(data);
      await loadBooks();
    } else {
      showToast(data.error || "Import failed", "error");
    }
  } catch {
    showToast("Import failed", "error");
  }
});

function showImportResults(data) {
  const modal = document.getElementById("import-modal");
  const summary = document.getElementById("import-summary");
  const details = document.getElementById("import-details");
  summary.textContent = "";
  details.textContent = "";

  const p = document.createElement("p");
  p.textContent = data.imported + " imported, " + data.skipped + " skipped, " + data.errors + " errors";
  summary.appendChild(p);

  if (data.details && data.details.length > 0) {
    const ul = document.createElement("ul");
    for (const d of data.details) {
      const li = document.createElement("li");
      li.textContent = "Row " + d.row + ": " + d.reason + (d.isbn ? " (ISBN: " + d.isbn + ")" : "");
      ul.appendChild(li);
    }
    details.appendChild(ul);
  }

  modal.hidden = false;
}

document.getElementById("import-close")?.addEventListener("click", () => {
  document.getElementById("import-modal").hidden = true;
});
document.getElementById("import-modal")?.addEventListener("click", (e) => {
  if (e.target === e.currentTarget) e.currentTarget.hidden = true;
});

// ---- Series Overview ----
let seriesData = [];
let toBuyCounts = null; // normalized series name -> suggestion count; null when /suggestions failed
const seriesPanel = document.getElementById("series-panel");
const seriesEditDialog = document.getElementById("series-edit-dialog");
let seriesEditing = null;
let seriesEditPrefilledChecked = null;
let seriesEditInitial = null; // form values as opened, to send only what the user changed

document.getElementById("series-toggle")?.addEventListener("click", toggleSeries);
document.getElementById("series-filter")?.addEventListener("input", renderSeriesPanel);
document.getElementById("series-active-only")?.addEventListener("change", loadSeries);
document.getElementById("series-edit-close")?.addEventListener("click", closeSeriesEdit);
document.getElementById("series-edit-cancel")?.addEventListener("click", closeSeriesEdit);
seriesEditDialog?.addEventListener("click", (e) => {
  if (e.target === e.currentTarget) closeSeriesEdit();
});
document.getElementById("series-edit-form")?.addEventListener("submit", submitSeriesEdit);

function toggleSeries() {
  const opening = seriesPanel.hidden;
  if (opening && !document.getElementById("stats-panel").hidden) toggleStats();
  if (opening && !document.getElementById("suggestions-panel").hidden) toggleSuggestions();
  seriesPanel.hidden = !opening;
  const btn = document.getElementById("series-toggle");
  btn?.classList.toggle("active", opening);
  btn?.setAttribute("aria-pressed", String(opening));
  if (opening) loadSeries();
}

async function loadSeries() {
  const list = document.getElementById("series-list");
  const activeOnly = document.getElementById("series-active-only").checked;
  try {
    const [series, suggestions] = await Promise.all([
      apiGet(activeOnly ? "/series?status=active" : "/series"),
      apiGet("/suggestions").catch(() => null),
    ]);
    seriesData = series || [];
    toBuyCounts = suggestions
      ? new Map(suggestions.map((g) => [normalizeSeries(g.series), g.books.length]))
      : null;
    renderSeriesPanel();
  } catch {
    list.textContent = "Failed to load series.";
  }
}

function seriesCell(...lines) {
  const td = document.createElement("td");
  for (const line of lines) {
    if (line === null) continue;
    const d = document.createElement("div");
    if (typeof line === "string") d.textContent = line;
    else { d.className = line.cls; d.textContent = line.text; }
    td.appendChild(d);
  }
  return td;
}

function renderSeriesPanel() {
  const list = document.getElementById("series-list");
  list.textContent = "";
  const q = document.getElementById("series-filter").value.trim().toLowerCase();
  const rows = seriesData.filter((s) => !q || s.name.toLowerCase().includes(q));
  if (rows.length === 0) {
    const p = document.createElement("p");
    p.className = "stat-empty";
    p.textContent = seriesData.length === 0
      ? "No series yet. Add a series to a book to see it here."
      : "No series match the filter.";
    list.appendChild(p);
    return;
  }
  const table = document.createElement("table");
  table.className = "series-table";
  const head = table.createTHead().insertRow();
  for (const t of ["Series", "In your library", "Latest released", "Upcoming", "To buy", ""]) {
    const th = document.createElement("th");
    th.textContent = t;
    head.appendChild(th);
  }
  const body = table.createTBody();
  for (const s of rows) {
    const tr = body.insertRow();
    const nameTd = document.createElement("td");
    const link = document.createElement("button");
    link.type = "button";
    link.className = "series-name-link";
    link.textContent = s.name;
    link.addEventListener("click", () => {
      toggleSeries();
      setSeriesFilter(s.name);
    });
    nameTd.appendChild(link);
    tr.appendChild(nameTd);
    tr.appendChild(seriesCell(s.statusText || "\u2014"));
    const checked = s.checkedAt ? { cls: "series-checked", text: "checked " + s.checkedAt } : null;
    tr.appendChild(seriesCell(s.latestReleased || "\u2014", checked));
    tr.appendChild(seriesCell(s.upcoming || "\u2014", checked));
    const buyTd = seriesCell(toBuyCounts ? String(toBuyCounts.get(normalizeSeries(s.name)) || 0) : "\u2014");
    const addBook = document.createElement("button");
    addBook.type = "button";
    addBook.className = "series-edit-btn";
    addBook.textContent = "+";
    addBook.title = "Add a book to buy";
    addBook.setAttribute("aria-label", "Add book to " + s.name);
    addBook.addEventListener("click", () => openSeriesBookDialog(s.name, null));
    buyTd.appendChild(addBook);
    tr.appendChild(buyTd);
    const actTd = document.createElement("td");
    const edit = document.createElement("button");
    edit.type = "button";
    edit.className = "series-edit-btn";
    edit.textContent = "\u270E";
    edit.title = "Edit series";
    edit.setAttribute("aria-label", "Edit series " + s.name);
    edit.addEventListener("click", () => openSeriesEdit(s));
    actTd.appendChild(edit);
    tr.appendChild(actTd);
  }
  list.appendChild(table);
}

function openSeriesEdit(s) {
  seriesEditing = s;
  document.getElementById("series-edit-name").value = s.name;
  document.getElementById("series-edit-latest").value = s.latestReleased || "";
  document.getElementById("series-edit-upcoming").value = s.upcoming || "";
  const now = new Date();
  const localToday = [
    now.getFullYear(),
    String(now.getMonth() + 1).padStart(2, "0"),
    String(now.getDate()).padStart(2, "0"),
  ].join("-");
  document.getElementById("series-edit-checked").value =
    s.checkedAt || localToday;
  document.getElementById("series-edit-notes").value = s.notes || "";
  seriesEditInitial = {
    latestReleased: s.latestReleased || null,
    upcoming: s.upcoming || null,
    checkedAt: s.checkedAt || null,
    notes: s.notes || null,
  };
  seriesEditPrefilledChecked = s.checkedAt || localToday;
  seriesEditDialog.hidden = false;
  document.getElementById("series-edit-latest").focus();
}

function closeSeriesEdit() {
  seriesEditDialog.hidden = true;
  seriesEditing = null;
  seriesEditInitial = null;
}

async function submitSeriesEdit(e) {
  e.preventDefault();
  if (!seriesEditing) return;
  const val = (id) => document.getElementById(id).value.trim() || null;
  const form = {
    latestReleased: val("series-edit-latest"),
    upcoming: val("series-edit-upcoming"),
    checkedAt: val("series-edit-checked"),
    notes: val("series-edit-notes"),
  };
  // Send only what the user changed, so a rename onto an existing series
  // cannot overwrite that series' own fields with the form's old values.
  const body = {};
  for (const key of Object.keys(form)) {
    if (form[key] !== seriesEditInitial[key]) body[key] = form[key];
  }
  // A pure rename (or untouched prefilled date) must not stamp a check date.
  const onlyDatePrefill =
    Object.keys(body).length === 1 &&
    body.checkedAt === seriesEditPrefilledChecked &&
    seriesEditInitial.checkedAt === null;
  if (onlyDatePrefill) delete body.checkedAt;
  const oldName = seriesEditing.name;
  const newName = document.getElementById("series-edit-name").value.trim();
  const renamed = newName && newName !== oldName;
  if (renamed) body.name = newName;
  try {
    await apiPut("/series?name=" + encodeURIComponent(oldName), body);
    closeSeriesEdit();
    showToast("Series saved");
    if (renamed) {
      seriesNamesLoaded = false;
      if (normalizeSeries(currentSeriesFilter) === normalizeSeries(oldName)) {
        currentSeriesFilter = newName;
      }
      await loadBooks();
      refreshCurrentView();
    }
    await loadSeries();
  } catch (err) {
    showToast(err.message || "Failed to save series", "error");
  }
}

// ---- To buy (purchase suggestions) ----
const suggestionsPanel = document.getElementById("suggestions-panel");
const seriesBookDialog = document.getElementById("series-book-dialog");
let suggestionsData = [];
let seriesBookEditing = null; // { series, book|null }
let seriesBookInitial = null;

document.getElementById("suggestions-toggle")?.addEventListener("click", toggleSuggestions);
document.getElementById("suggestions-filter")?.addEventListener("input", renderSuggestions);
document.getElementById("suggestions-sort")?.addEventListener("change", renderSuggestions);
document.querySelectorAll('input[name="suggestions-status"]').forEach((r) =>
  r.addEventListener("change", loadSuggestions));
document.getElementById("series-book-close")?.addEventListener("click", closeSeriesBookDialog);
document.getElementById("series-book-cancel")?.addEventListener("click", closeSeriesBookDialog);
document.getElementById("series-book-delete")?.addEventListener("click", deleteSeriesBook);
seriesBookDialog?.addEventListener("click", (e) => {
  if (e.target === e.currentTarget) closeSeriesBookDialog();
});
document.getElementById("series-book-form")?.addEventListener("submit", submitSeriesBook);

function toggleSuggestions() {
  const opening = suggestionsPanel.hidden;
  if (opening && !document.getElementById("stats-panel").hidden) toggleStats();
  if (opening && !seriesPanel.hidden) toggleSeries();
  suggestionsPanel.hidden = !opening;
  const btn = document.getElementById("suggestions-toggle");
  btn?.classList.toggle("active", opening);
  btn?.setAttribute("aria-pressed", String(opening));
  if (opening) loadSuggestions();
}

async function loadSuggestions() {
  const list = document.getElementById("suggestions-list");
  const status = document.querySelector('input[name="suggestions-status"]:checked')?.value || "all";
  try {
    suggestionsData = (await apiGet(status === "all" ? "/suggestions" : "/suggestions?status=" + status)) || [];
    renderSuggestions();
  } catch {
    list.textContent = "Failed to load suggestions.";
  }
}

function formatBookNumber(n) {
  return "Book " + String(n);
}

function suggestionDateText(b) {
  if (b.upcoming) return b.releaseDate ? formatDate(b.releaseDate) : (b.releaseNote || "");
  return b.releaseDate ? "Out " + formatDate(b.releaseDate) : (b.releaseNote || "");
}

function createSuggestionCover(src, title) {
  const wrap = document.createElement("div");
  wrap.className = "book-cover suggestion-cover";
  const ph = document.createElement("div");
  ph.className = "cover-placeholder";
  const t = document.createElement("span");
  t.className = "cover-placeholder-title";
  t.textContent = title || "";
  ph.appendChild(t);
  wrap.appendChild(ph);
  if (src) {
    const img = new Image();
    img.onload = () => {
      img.alt = title || "Book cover";
      wrap.textContent = "";
      wrap.appendChild(img);
    };
    img.onerror = () => {}; // keep placeholder
    img.src = src;
  }
  return wrap;
}

function createSuggestionCard(group, b) {
  const card = document.createElement("div");
  card.className = "suggestion-card";
  card.appendChild(createSuggestionCover(b.hasCover ? `/series-books/${b.id}/cover` : null, b.title));
  const num = document.createElement("div");
  num.className = "suggestion-number";
  num.textContent = formatBookNumber(b.number);
  card.appendChild(num);
  if (b.title) {
    const t = document.createElement("div");
    t.className = "suggestion-title";
    t.textContent = b.title;
    card.appendChild(t);
  }
  const when = document.createElement("div");
  when.className = "suggestion-date";
  if (b.upcoming) {
    const badge = document.createElement("span");
    badge.className = "suggestion-badge";
    badge.textContent = "Upcoming";
    when.appendChild(badge);
    const txt = suggestionDateText(b);
    if (txt) when.appendChild(document.createTextNode(" \u00B7 " + txt));
  } else {
    when.textContent = suggestionDateText(b);
  }
  card.appendChild(when);
  const actions = document.createElement("div");
  actions.className = "suggestion-actions";
  if (b.url) {
    const a = document.createElement("a");
    a.href = b.url;
    a.target = "_blank";
    a.rel = "noopener noreferrer";
    a.textContent = "Store";
    actions.appendChild(a);
  }
  const edit = document.createElement("button");
  edit.type = "button";
  edit.className = "series-edit-btn";
  edit.textContent = "\u270E";
  edit.title = "Edit book";
  edit.setAttribute("aria-label", "Edit " + formatBookNumber(b.number) + " of " + group.series);
  edit.addEventListener("click", () => openSeriesBookDialog(group.series, b));
  actions.appendChild(edit);
  card.appendChild(actions);
  return card;
}

const compareText = (a, b) => (a || "").localeCompare(b || "", undefined, { sensitivity: "base" });

// Earliest release date among the group's upcoming books; null when none has a date.
function nextReleaseDate(g) {
  const dates = g.books.filter((b) => b.upcoming && b.releaseDate).map((b) => b.releaseDate).sort();
  return dates.length ? dates[0] : null;
}

// Server order is "series with books out first, then A–Z"; the panel's sort select re-orders it.
function sortSuggestionGroups(groups, sort) {
  const bySeries = (a, b) => compareText(a.series, b.series);
  const sorted = groups.slice();
  if (sort === "author") {
    sorted.sort((a, b) => (!a.author - !b.author) || compareText(a.author, b.author) || bySeries(a, b));
  } else if (sort === "next") {
    sorted.sort((a, b) => {
      const da = nextReleaseDate(a), db = nextReleaseDate(b);
      if (da && db && da !== db) return da < db ? -1 : 1;
      return (!da - !db) || bySeries(a, b);
    });
  } else if (sort === "recent") {
    // Series whose latest owned book was bought most recently first; undated last
    sorted.sort((a, b) => {
      const da = a.lastPurchasedAt, db = b.lastPurchasedAt;
      if (da && db && da !== db) return da > db ? -1 : 1;
      return (!da - !db) || bySeries(a, b);
    });
  } else if (sort === "series") {
    sorted.sort(bySeries);
  }
  return sorted;
}

function renderSuggestions() {
  const list = document.getElementById("suggestions-list");
  list.textContent = "";
  const q = document.getElementById("suggestions-filter").value.trim().toLowerCase();
  const sort = document.getElementById("suggestions-sort")?.value || "series";
  const groups = sortSuggestionGroups(
    suggestionsData.filter((g) => !q || g.series.toLowerCase().includes(q)), sort);
  if (groups.length === 0) {
    const p = document.createElement("p");
    p.className = "stat-empty";
    p.textContent = suggestionsData.length === 0 ? "Nothing to buy right now." : "No series match the filter.";
    list.appendChild(p);
    return;
  }
  for (const g of groups) {
    const section = document.createElement("section");
    section.className = "suggestion-group";
    const head = document.createElement("div");
    head.className = "suggestion-header";
    head.appendChild(createSuggestionCover(g.coverBookId ? `/books/${g.coverBookId}/cover` : null, g.series));
    const info = document.createElement("div");
    info.className = "suggestion-header-info";
    const name = document.createElement("button");
    name.type = "button";
    name.className = "series-name-link suggestion-series-name";
    name.textContent = g.series;
    name.addEventListener("click", () => {
      toggleSuggestions();
      setSeriesFilter(g.series);
    });
    info.appendChild(name);
    const meta = document.createElement("div");
    meta.className = "suggestion-meta";
    meta.textContent = [g.author, g.statusText].filter(Boolean).join(" \u00B7 ");
    info.appendChild(meta);
    head.appendChild(info);
    const side = document.createElement("div");
    side.className = "suggestion-header-side";
    const count = document.createElement("div");
    count.className = "suggestion-count";
    count.textContent = g.books.length + " to buy";
    side.appendChild(count);
    const add = document.createElement("button");
    add.type = "button";
    add.className = "btn-cancel";
    add.textContent = "Add book";
    add.addEventListener("click", () => openSeriesBookDialog(g.series, null));
    side.appendChild(add);
    head.appendChild(side);
    section.appendChild(head);
    const cards = document.createElement("div");
    cards.className = "suggestion-cards";
    for (const b of g.books) cards.appendChild(createSuggestionCard(g, b));
    section.appendChild(cards);
    list.appendChild(section);
  }
}

function openSeriesBookDialog(series, b) {
  seriesBookEditing = { series, book: b };
  document.getElementById("series-book-title").textContent = (b ? "Edit book" : "Add book") + " \u2013 " + series;
  const set = (id, v) => { document.getElementById(id).value = v ?? ""; };
  set("series-book-number", b ? b.number : "");
  set("series-book-name", b?.title);
  set("series-book-date", b?.releaseDate);
  set("series-book-note", b?.releaseNote);
  set("series-book-url", b?.url);
  set("series-book-cover", b?.coverUrl);
  seriesBookInitial = {
    coverUrl: b?.coverUrl || null,
    title: b?.title || null,
    releaseDate: b?.releaseDate || null,
    releaseNote: b?.releaseNote || null,
    url: b?.url || null,
  };
  document.getElementById("series-book-delete").hidden = !b;
  document.getElementById("series-book-number").readOnly = !!b;
  seriesBookDialog.hidden = false;
  document.getElementById(b ? "series-book-name" : "series-book-number").focus();
}

function closeSeriesBookDialog() {
  seriesBookDialog.hidden = true;
  seriesBookEditing = null;
  seriesBookInitial = null;
}

async function submitSeriesBook(e) {
  e.preventDefault();
  if (!seriesBookEditing) return;
  const val = (id) => document.getElementById(id).value.trim() || null;
  const number = Number(document.getElementById("series-book-number").value);
  if (document.getElementById("series-book-number").value === "" || !Number.isFinite(number)) {
    showToast("Number is required", "error");
    return;
  }
  const form = {
    title: val("series-book-name"),
    releaseDate: val("series-book-date"),
    releaseNote: val("series-book-note"),
    url: val("series-book-url"),
  };
  const body = { number };
  for (const key of Object.keys(form)) {
    // A new book sends every filled field; an edit sends only what changed.
    if (seriesBookEditing.book ? form[key] !== seriesBookInitial[key] : form[key] !== null) body[key] = form[key];
  }
  const cover = val("series-book-cover");
  // An edit sends the cover URL when it changed (null clears); a new book only when filled.
  if (seriesBookEditing.book ? cover !== seriesBookInitial.coverUrl : cover) body.coverUrl = cover;
  try {
    const saved = await apiPut("/series/books?name=" + encodeURIComponent(seriesBookEditing.series), body);
    closeSeriesBookDialog();
    showToast(saved && saved.owned
      ? "Book saved (you already own it, so it is not shown here)"
      : "Book saved");
    await loadSuggestions();
    if (!document.getElementById("series-panel").hidden) await loadSeries();
  } catch (err) {
    showToast(err.message || "Failed to save book", "error");
  }
}

async function deleteSeriesBook() {
  const b = seriesBookEditing?.book;
  if (!b) return;
  if (!confirm(`Delete book ${b.number} from ${seriesBookEditing.series}?`)) return;
  try {
    await apiDelete("/series-books/" + b.id);
    closeSeriesBookDialog();
    showToast("Book deleted");
    await loadSuggestions();
    if (!document.getElementById("series-panel").hidden) await loadSeries();
  } catch (err) {
    showToast(err.message || "Failed to delete book", "error");
  }
}

// ---- Stats Dashboard ----
document.getElementById("stats-toggle")?.addEventListener("click", toggleStats);

async function toggleStats() {
  const panel = document.getElementById("stats-panel");
  if (!panel) return;
  const isHidden = panel.hidden;
  if (isHidden && !document.getElementById("series-panel").hidden) toggleSeries();
  if (isHidden && !document.getElementById("suggestions-panel").hidden) toggleSuggestions();
  panel.hidden = !isHidden;
  const statsBtn = document.getElementById("stats-toggle");
  statsBtn?.classList.toggle("active", isHidden);
  statsBtn?.setAttribute("aria-pressed", String(isHidden));
  if (isHidden) {
    try {
      const data = await apiGet("/books/stats");
      renderStats(data);
    } catch {
      document.getElementById("stats-panel").textContent = "Failed to load statistics.";
    }
  }
}

function renderStats(data) {
  // Total books
  const totalEl = document.getElementById("stat-total");
  totalEl.textContent = "";
  const h = (tag, cls, text) => { const e = document.createElement(tag); if (cls) e.className = cls; if (text !== undefined) e.textContent = text; return e; };
  totalEl.appendChild(h("h3", "stat-heading", "Total Books"));
  totalEl.appendChild(h("div", "stat-big-number", String(data.totalBooks)));

  // Status breakdown
  const statusLabels = { WANT_TO_READ: "Want to Read", READING: "Reading", FINISHED: "Finished", DNF: "Did Not Finish" };
  const statusColors = { WANT_TO_READ: "var(--status-want)", READING: "var(--status-reading)", FINISHED: "var(--status-finished)", DNF: "var(--status-dnf)" };
  const statusEl = document.getElementById("stat-status");
  statusEl.textContent = "";
  statusEl.appendChild(h("h3", "stat-heading", "By Status"));
  if (data.totalBooks > 0) {
    for (const [key, label] of Object.entries(statusLabels)) {
      const count = (data.byStatus && data.byStatus[key]) || 0;
      const pct = Math.round((count / data.totalBooks) * 100);
      statusEl.appendChild(makeBarRow(label, pct, count, statusColors[key]));
    }
  } else {
    statusEl.appendChild(h("p", "stat-empty", "No books yet"));
  }

  // Genre breakdown
  const genreEl = document.getElementById("stat-genres");
  genreEl.textContent = "";
  genreEl.appendChild(h("h3", "stat-heading", "Top Genres"));
  if (data.byGenre && Object.keys(data.byGenre).length > 0) {
    const sorted = Object.entries(data.byGenre).sort((a, b) => b[1] - a[1]).slice(0, 8);
    const max = sorted[0][1];
    for (const [genre, count] of sorted) {
      const pct = Math.round((count / max) * 100);
      const label = genre === "null" ? "Unclassified" : genre;
      genreEl.appendChild(makeBarRow(label, pct, count));
    }
  } else {
    genreEl.appendChild(h("p", "stat-empty", "No genre data"));
  }

  // Ratings
  const ratingsEl = document.getElementById("stat-ratings");
  ratingsEl.textContent = "";
  ratingsEl.appendChild(h("h3", "stat-heading", "Ratings"));
  if (data.ratings) {
    const avg = data.ratings.average || 0;
    const sub = h("div", "stat-sub");
    sub.textContent = "Average: " + (avg > 0 ? avg.toFixed(1) : "N/A") + " \u00B7 Unrated: " + data.ratings.unrated;
    ratingsEl.appendChild(sub);
    if (data.ratings.distribution && Object.keys(data.ratings.distribution).length > 0) {
      const dist = data.ratings.distribution;
      const maxCount = Math.max(...Object.values(dist), 1);
      const keys = Object.keys(dist).map(Number).sort((a, b) => b - a);
      for (const k of keys) {
        const pct = Math.round((dist[k] / maxCount) * 100);
        const label = Number.isInteger(k) ? k + " \u2605" : k.toFixed(1) + " \u2605";
        ratingsEl.appendChild(makeBarRow(label, pct, dist[k]));
      }
    }
  }

  // Pages
  const pagesEl = document.getElementById("stat-pages");
  pagesEl.textContent = "";
  pagesEl.appendChild(h("h3", "stat-heading", "Pages"));
  if (data.pages) {
    pagesEl.appendChild(h("div", "stat-big-number", (data.pages.totalRead || 0).toLocaleString()));
    pagesEl.appendChild(h("div", "stat-sub", "pages read (finished books)"));
    if (data.pages.averagePerBook > 0) {
      const avgSub = h("div", "stat-sub", "Average: " + data.pages.averagePerBook + " pages/book");
      avgSub.style.marginTop = "0.5rem";
      pagesEl.appendChild(avgSub);
    }
  }

  // Finished by month
  const monthlyEl = document.getElementById("stat-monthly");
  monthlyEl.textContent = "";
  monthlyEl.appendChild(h("h3", "stat-heading", "Books Finished by Month"));
  if (data.finishedByMonth && Object.keys(data.finishedByMonth).length > 0) {
    const entries = Object.entries(data.finishedByMonth);
    const max = Math.max(...entries.map(e => e[1]), 1);
    for (const [month, count] of entries) {
      const pct = Math.round((count / max) * 100);
      monthlyEl.appendChild(makeBarRow(month, pct, count));
    }
  } else {
    monthlyEl.appendChild(h("p", "stat-empty", "No finished books yet"));
  }

  // Top authors
  const authorsEl = document.getElementById("stat-authors");
  authorsEl.textContent = "";
  authorsEl.appendChild(h("h3", "stat-heading", "Top Authors"));
  if (data.topAuthors && data.topAuthors.length > 0) {
    const ol = document.createElement("ol");
    ol.className = "stat-list";
    for (const a of data.topAuthors) {
      const li = document.createElement("li");
      const nameSpan = h("span", "stat-list-name", a.author);
      const countSpan = h("span", "stat-list-count", a.count + " book" + (a.count !== 1 ? "s" : ""));
      li.appendChild(nameSpan);
      li.appendChild(countSpan);
      ol.appendChild(li);
    }
    authorsEl.appendChild(ol);
  } else {
    authorsEl.appendChild(h("p", "stat-empty", "No authors yet"));
  }

  // Recently finished
  const recentEl = document.getElementById("stat-recent");
  recentEl.textContent = "";
  recentEl.appendChild(h("h3", "stat-heading", "Recently Finished"));
  if (data.recentlyFinished && data.recentlyFinished.length > 0) {
    const ul = document.createElement("ul");
    ul.className = "stat-recent-list";
    for (const b of data.recentlyFinished) {
      const li = document.createElement("li");
      const strong = h("strong", null, b.title || "Untitled");
      li.appendChild(strong);
      const byText = " by " + (b.author || "Unknown") + (b.rating > 0 ? " \u00B7 " + b.rating.toFixed(1) + " \u2605" : "");
      li.appendChild(document.createTextNode(byText));
      ul.appendChild(li);
    }
    recentEl.appendChild(ul);
  } else {
    recentEl.appendChild(h("p", "stat-empty", "No finished books yet"));
  }
}

function makeBarRow(label, pct, value, color) {
  const row = document.createElement("div");
  row.className = "bar-row";
  const labelSpan = document.createElement("span");
  labelSpan.className = "bar-label";
  labelSpan.textContent = label;
  const track = document.createElement("div");
  track.className = "bar-track";
  const fill = document.createElement("div");
  fill.className = "bar-fill";
  fill.style.width = pct + "%";
  if (color) fill.style.background = color;
  track.appendChild(fill);
  const valueSpan = document.createElement("span");
  valueSpan.className = "bar-value";
  valueSpan.textContent = String(value);
  row.appendChild(labelSpan);
  row.appendChild(track);
  row.appendChild(valueSpan);
  return row;
}

// ---- Pagination Buttons ----
document.getElementById("prev-page")?.addEventListener("click", () => {
  if (currentPage > 1) {
    currentPage--;
    renderFilteredBooks();
  }
});
document.getElementById("next-page")?.addEventListener("click", () => {
  if (currentPage < totalPages) {
    currentPage++;
    renderFilteredBooks();
  }
});

// ---- Auth UI ----
const WRITE_CONTROLS = "#add-btn, #new-shelf-btn, #scan-btn, #bulk-scan-btn, #import-btn, #refresh-library-btn";

(function setupAuth() {
  const logoutBtn = document.getElementById("logout-btn");
  const loginBtn = document.getElementById("login-btn");
  // Always ask the server: a username left in localStorage from normal mode must not
  // hide dev mode (it used to show "Logout" and no badge).
  enableDevModeIfAuthDisabled(loginBtn, logoutBtn);
  if (!isAuthenticated()) {
    // Hide write controls for unauthenticated users
    document.querySelectorAll(WRITE_CONTROLS).forEach(
      el => el.style.display = "none"
    );
    if (loginBtn) loginBtn.style.display = "";
  } else {
    if (logoutBtn) {
      logoutBtn.style.display = "";
      logoutBtn.addEventListener("click", function() {
        // The cookie is HttpOnly, so only the server can clear it
        fetch(API + "/auth/logout", { method: "POST" })
          .catch(() => {})
          .finally(() => {
            localStorage.removeItem("username");
            window.location.href = "/login.html";
          });
      });
    }
  }
})();

// Local dev mode (server started with AUTH_DISABLED=true): no login needed, so show
// everything a logged-in user would see and mark the page clearly as dev mode.
async function enableDevModeIfAuthDisabled(loginBtn, logoutBtn) {
  try {
    const config = await fetch(API + "/auth/config").then((r) => r.json());
    if (config.authRequired !== false) return;
  } catch {
    return;
  }
  document.querySelectorAll(WRITE_CONTROLS).forEach((el) => (el.style.display = ""));
  if (loginBtn) loginBtn.style.display = "none";
  if (logoutBtn) logoutBtn.style.display = "none"; // nothing to log out of
  localStorage.removeItem("username"); // stale hint from normal mode
  const badge = document.createElement("span");
  badge.className = "logout-btn dev-mode-badge";
  badge.textContent = "Dev mode";
  badge.title = "Server is running with AUTH_DISABLED=true: no login required";
  loginBtn?.parentNode?.insertBefore(badge, loginBtn);
}

// ---- Init ----
restoreSidebarState();
loadBooks();
loadCurrentGoal();
