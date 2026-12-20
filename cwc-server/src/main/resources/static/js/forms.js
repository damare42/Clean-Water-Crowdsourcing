/*
 * Form helpers of the web client: messages next to the field they are about.
 *
 * - Each field has an empty <p id="<field>-error" class="field-error" hidden> after it. An
 *   error fills it, marks the field aria-invalid and adds the message to the field's
 *   aria-describedby, so a screen reader reads it with the field; the first field in error
 *   gets the focus.
 * - The messages are the core's (model.Validation), given to the page by the server in the
 *   field's data-invalid attribute, so the page and the API say the same thing. The API
 *   checks everything again; an API message that is one of the fields' messages is shown at
 *   that field, any other in the form's alert.
 */
import {say} from './dom.js';

/** Plain decimal numbers only, as model.Validation: no exponents, hex, NaN or Infinity. */
const DECIMAL = /^[+-]?(\d+(\.\d*)?|\.\d+)$/;

/**
 * @param {string} text what was entered
 * @param {number} min the smallest value allowed
 * @param {number} max the largest value allowed
 * @returns {number|null} the number, or null if the text is not a plain number in [min, max]
 */
export function parseDecimal(text, min, max) {
    const trimmed = String(text ?? '').trim();
    if (!DECIMAL.test(trimmed)) {
        return null;
    }
    const value = Number.parseFloat(trimmed);
    return Number.isFinite(value) && value >= min && value <= max ? value + 0 : null;
}

function errorNode(input) {
    return document.getElementById(input.id + '-error');
}

function describedBy(input, id, add) {
    const ids = (input.getAttribute('aria-describedby') ?? '').split(/\s+/).filter((x) => x && x !== id);
    if (add) {
        ids.push(id);
    }
    if (ids.length > 0) {
        input.setAttribute('aria-describedby', ids.join(' '));
    } else {
        input.removeAttribute('aria-describedby');
    }
}

/** Shows (or, with an empty message, clears) the error of one field. */
export function setFieldError(input, message) {
    const node = errorNode(input);
    if (!node) {
        return;
    }
    node.textContent = message ?? '';
    node.hidden = !message;
    describedBy(input, node.id, Boolean(message));
    if (message) {
        input.setAttribute('aria-invalid', 'true');
    } else {
        input.removeAttribute('aria-invalid');
    }
}

/** Clears every field error and the form's alert. */
export function clearErrors(form, alertNode) {
    form.querySelectorAll('[aria-invalid="true"]').forEach((input) => setFieldError(input, ''));
    say(alertNode, '');
}

/**
 * Shows the errors and moves the focus to the first field in error.
 *
 * @param {Array<{input: HTMLElement, message: string}>} errors in the form's order
 * @returns {boolean} whether there were errors
 */
export function showErrors(errors) {
    errors.forEach(({input, message}) => setFieldError(input, message));
    if (errors.length > 0) {
        errors[0].input.focus();
        return true;
    }
    return false;
}

/**
 * Shows an API refusal: at the field whose message it is (data-invalid), otherwise in the
 * form's alert (role="alert").
 */
export function showApiError(form, alertNode, message) {
    const input = [...form.querySelectorAll('[data-invalid]')].find((field) => field.dataset.invalid === message);
    if (input) {
        showErrors([{input, message}]);
    } else {
        say(alertNode, message);
    }
}
