package server.web.dto;

/**
 * New profile fields of the signed-in account. A missing (null) field keeps its value.
 *
 * @param firstName letters only
 * @param lastName  letters only
 * @param email     an e-mail address
 * @param phone     free text
 * @param address   free text
 */
public record ProfileUpdateRequest(String firstName, String lastName, String email, String phone,
                                   String address) {
}
